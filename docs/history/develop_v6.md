# SubDashboard v6 — 双层页面架构 + Binder 死亡回调保活

> **⚠️ 状态标记（2026-08-06）**：本文 ServicePage/OverlayPage 双层架构与 Binder.linkToDeath 保活机制仍为当前架构基础；保活握手广播名为更名前旧命名（现 `top.mlyr.rearsurface.REGISTER_KEEPER` 等）。

## 环境信息

| 项目 | 值 |
|---|---|
| 设备 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| Android | 16 (SDK 36, HyperOS 3.0.315.0) |
| Root | KernelSU |
| LSPosed | minVersion 93 |
| 背屏 | 904×572, 450 dpi, Display #1 |
| 包名 | `top.mlyr.subscreencenter` |
| 编译 | `$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"; .\gradlew.bat installDebug` |

---

## 一、架构概览

v6 有两个核心变更：

1. **双层页面架构**：将 v5 的单层 `Page → PageManager` 拆分为 `ServicePage`（全屏应用页）和 `OverlayPage`（叠加通知页）两层，由 `HostPresentation` 内两个 `FrameLayout` 堆叠承载。
2. **Binder 死亡回调保活**：利用 Linux 内核级 `Binder.linkToDeath()` 机制，APK 进程被 HyperOS 杀死后由 system_server 秒级拉起，代替 `START_STICKY`。

```
┌─ LSPosed 模块 (SubscreenHook) — 注入 system_server ─────┐
│ ├─ addWindowBegin / hasPermission (窗口准入)              │
│ ├─ PMS 捕获 → WAKE/SLEEP/BRIGHTNESS/AUTO_BRIGHTNESS      │
│ ├─ GET_BRIGHTNESS (亮度回读)                              │
│ ├─ REGISTER_KEEPER → Binder.linkToDeath → binderDied()   │
│ └─ Boot pull-up (handleLoadPackage + 5s)                  │
└────────────────────────────────────────────────────────────┘

┌─ 独立 APK (top.mlyr.subscreencenter) ────────────────────┐
│ ┌─ presentation/ (框架层, 零业务)                         │
│ │   ├─ ServicePage.kt          应用页抽象基类             │
│ │   ├─ ServicePageManager.kt   应用页调度器               │
│ │   ├─ OverlayPage.kt          通知页抽象基类             │
│ │   ├─ OverlayPageManager.kt   通知页调度器               │
│ │   └─ HostPresentation.kt     Presentation窗口 + 双层容器│
│ ├─ service/servicepage/                                  │
│ │   └─ DesktopPage.kt          主桌面（点阵时钟）          │
│ ├─ service/overlaypage/                                  │
│ │   └─ Charging.kt             充电动画 (Lottie)          │
│ ├─ SubScreenService.java       ForegroundService 生命周期  │
│ └─ MainActivity.kt             Compose 控制面板            │
└────────────────────────────────────────────────────────────┘
```

---

## 二、双层页面架构

### 2.1 容器层：HostPresentation

`HostPresentation` 是 Display #1（背屏 904×572）上的唯一 Presentation 窗口。内部使用两层 `FrameLayout` 堆叠：

```
root (FrameLayout)
  ├── appLayer (MATCH_PARENT × MATCH_PARENT)
  │     └── 由 ServicePageManager 管理
  └── overlayLayer (默认 GONE, 有 overlay 时 VISIBLE)
        └── 由 OverlayPageManager 管理
```

由于 FrameLayout 的天然堆叠特性（后添加者在顶层），`appLayer` 在下，`overlayLayer` 在上。

### 2.2 Compose 支持

`HostPresentation` 同时实现了 `LifecycleOwner` 和 `SavedStateRegistryOwner`，使 Compose 能在 Presentation 内正常运行：

```kotlin
class HostPresentation : Presentation, LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        // performRestore 必须在 lifecycle == INITIALIZED 时调用
        savedStateController.performRestore(savedInstanceState)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        val root = FrameLayout(ctx)
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        // ...
    }
}
```

生命周期状态与背屏亮灭联动：

| 事件 | lifecycle 状态 |
|------|---------------|
| `onCreate` | `CREATED` |
| `setupAndShow()` 调用后 | `STARTED` → `RESUMED` |
| 背屏熄灭（`onDisplayChanged`）| `RESUMED` → `STARTED` |
| 背屏点亮（`onDisplayChanged`）| `STARTED` → `RESUMED` |
| `dismiss()` | `DESTROYED` |

Compose 页面通过在 `createView()` 中返回 `ComposeView` 接入，配置 `DisposeOnDetachedFromWindow` 策略确保切页时自动清理 composition。

### 2.3 ServicePage 层

`ServicePage` 是占据全屏的应用型页面。一次只有一个激活，切换是全量替换。

```kotlin
abstract class ServicePage(val id: String) {
    abstract fun createView(context: Context, display: Display): View
    open fun onAttach(context: Context, display: Display, initialScreenOn: Boolean) {}
    open fun onDetach() {}
    open fun onDisplayStateChanged(on: Boolean) {}
}
```

**ServicePageManager 调度器**：

```kotlin
fun switchTo(id, display, initialScreenOn) {
    旧页.onDetach()           // 释放线程/传感器/监听器
    container.removeAllViews()
    新页.createView()          // 构建 View 层级
    container.addView(新View,
        FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))  // 显式 MATCH_PARENT
    新页.onAttach()            // 启动后台资源
}
```

**关键设计决策**：

1. **切换顺序不可违反** — `onDetach(旧)` 先于 `createView(新)`，防止资源抢占（如两个 Camera 同时打开）。
2. **显式 MATCH_PARENT** — Android 12+ 的 `FrameLayout.generateDefaultLayoutParams()` 返回 `WRAP_CONTENT`，不显式传参会导致 ComposeView 无法撑满。
3. **技术栈自由** — `createView()` 只返回 `View`，不限制渲染方式。

`onDetach` 的语义是"显式释放"——`removeAllViews()` 只移除 View，不关闭后台线程/传感器/回调。每个页面必须自己在 `onDetach()` 中做这些事。

### 2.4 OverlayPage 层

`OverlayPage` 是以卡片或动画形式叠加在 `ServicePage` 上方的短暂通知。同一时刻可以有 0 到多个 overlay 共存。

```kotlin
abstract class OverlayPage(val id: String) {
    abstract fun createView(context: Context, display: Display): View
    open fun onShow(view: View) {}
    open fun onDismiss(view: View) {}
}
```

**OverlayPageManager 调度器**：

```kotlin
fun show(page, context, display) {
    dismiss(page.id)                 // 先清除同 id 旧实例
    val view = page.createView()
    container.addView(view)          // 使用 View 自带的 LayoutParams
    container.visibility = VISIBLE
    page.onShow(view)
}

fun dismiss(id) {
    page.onDismiss(view)
    container.removeView(view)
    if (overlays.isEmpty()) container.visibility = GONE
}
```

每个 OverlayPage 的 `createView()` 返回的 View 自带 `layoutParams`（决定尺寸、位置、gravity）。管理器不做任何布局约束——由页面自决。

**当前实现**：`Charging.kt` — 插电时显示 570×90 的 Lottie 充电动画（`charging_1.json`），居中置顶，4 秒后自动消失。

### 2.5 ServicePage vs OverlayPage 对比

| 维度 | ServicePage | OverlayPage |
|------|------------|------------|
| 占据范围 | 全屏 | 任意（View 自定） |
| 持久性 | 常住直到被替换 | 短暂（通常 4s 自动消失） |
| 生命周期 | `createView` / `onAttach` / `onDetach` / `onDisplayStateChanged` | `createView` / `onShow` / `onDismiss` |
| 并发数 | 1 | 0..N（`LinkedHashMap` 管理） |
| 切换方式 | `switchTo()` 替换 | `show()` 叠加, `dismiss()` 移除 |
| 渲染技术 | Compose / Canvas / ViewGroup | Lottie / ComposeView |

### 2.6 当前页面

| 页面 | id | 类型 | 渲染方式 |
|------|-----|------|---------|
| `DesktopPage` | `"desktop"` | ServicePage | Compose — Canvas 点阵时钟 |

默认启动 `DesktopPage`，不再使用 Cycle Page 轮换（相关代码已移除）。

---

## 三、Binder 死亡回调保活机制

### 3.1 问题背景

v2 已验证 HyperOS 对第三方 App 的保活压制非常激进——`ForegroundService` + `START_STICKY` 在杀后台后不一定可靠恢复。需要一种不受 Android 上层调度策略影响的底层保活手段。

### 3.2 原理

`Binder.linkToDeath(DeathRecipient, 0)` 是 Linux Binder 驱动的内核级通知。当持有该 Binder 的进程死亡时，内核直接通知注册了死亡回调的进程。这条路径不经过 AMS 调度决策、不受任何 Android 应用层策略影响。

### 3.3 握手流程

```
┌─ APK (top.mlyr.subscreencenter) ──────────┐
│ SubScreenService.onCreate()                │
│   → createPresentation()                   │
│   → sendKeeperBinder()                     │
│       → new Binder()                       │
│       → sendBroadcast(REGISTER_KEEPER)     │
└─────────────────┬──────────────────────────┘
                  │ (跨进程广播)
┌─────────────────▼──────────────────────────┐
│ SubscreenHook (system_server)              │
│   onReceive(REGISTER_KEEPER)               │
│     → binder = extras.getBinder("binder")  │
│     → linkKeeper(ctx, binder)              │
│         → unlinkKeeper()  (解绑旧绑定)     │
│         → isBinderAlive() 检查             │
│         → linkToDeath(recipient) 注册      │
└────────────────────────────────────────────┘
```

### 3.4 死亡触达与拉起

```
APK 进程被 HyperOS kill
  → 内核通知 system_server: binder died
    → binderDied()
      → unlinkKeeper()        # 清理 Binder 驱动残留
      → startService(SubScreenService)  # 静默拉起（不弹 UI）
        → APK 重新启动
          → SubScreenService.onCreate()
            → sendKeeperBinder()  # 重新握手（循环）
```

### 3.5 竞态与异常防御

完整的 `linkKeeper` 实现覆盖了三条异常路径：

```java
private static void linkKeeper(Context ctx, IBinder binder) {
    if (binder == null) return;

    // 1. 先安全解除旧绑定（无论残留或失效）
    unlinkKeeper();

    // 2. 竞态检查：进程在注册瞬间已死亡
    if (!binder.isBinderAlive()) {
        startApk(ctx);   // 立即同步拉起
        return;
    }

    // 3. 注册死亡回调
    try {
        binder.linkToDeath(keeperDeathRecipient, 0);
        keeperBinder = binder;
        keeperCtx = new WeakReference<>(ctx);
    } catch (Throwable t) {
        // RemoteException / DeadObjectException: 进程正在死亡
        startApk(ctx);   // 立即同步拉起
    }
}

private static void unlinkKeeper() {
    if (keeperBinder == null) return;
    try {
        keeperBinder.unlinkToDeath(keeperDeathRecipient, 0);
    } catch (Throwable ignored) {}
    keeperBinder = null;
}
```

`binderDied` 回调中也显式调用 `unlinkToDeath`——虽然内核在触发死亡通知时已处理了驱动记录，但显式解绑是防止隐蔽内存泄漏的最佳实践。

**Context 持有**：`keeperCtx` 使用 `WeakReference<Context>`，防止 system_server 长期持有 APK Context 对象泄漏。

### 3.6 拉起策略

`startApk` 使用 `startService(SubScreenService)` 而非 `startActivity(MainActivity)`——拉起不弹前台 UI，对用户透明。

```java
private static void startApk(Context ctx) {
    Intent i = new Intent();
    i.setClassName("top.mlyr.subscreencenter",
                   "top.mlyr.subscreen.SubScreenService");
    ctx.startService(i);
}
```

`SubScreenService` 的 `android:exported="true"` 允许 system_server 直接启动。

### 3.7 Boot Pull-Up

开机后首次启动 APK 使用独立于 `handleDualScreenCoverEvent` 的路径——在 `handleLoadPackage("android")` 中获取系统 Context 后延迟 5 秒拉起，不依赖用户首次背屏交互：

```java
// SubscreenHook.handleLoadPackage — 所有 Hook 安装完成后
ActivityThread at = ActivityThread.currentActivityThread();
Context ctx = at.getSystemContext();
new Handler(Looper.getMainLooper())
    .postDelayed(() -> startApk(ctx), 5000);
```

**已知限制**：Android 的 "stopped state" 机制——应用安装后/强制停止后首次运行前，AMS 静默拒绝 `startService`。解决方式是开机后用户手动点开 App 一次（解除 stopped 状态），后续所有保活逻辑完全自动。这是可接受的折中。

### 3.8 拉起触发 LSPosed 日志

| 触发路径 | LSPosed 日志 |
|---------|-------------|
| 开机 boot pull-up | `boot pull-up scheduled (5s)` → `KEEPER pull-up sent` |
| `linkToDeath` 时 binder 已死 | `binder dead on arrival, restarting` → `KEEPER pull-up sent` |
| `linkToDeath` 抛异常 | `link failed, restarting: ...` → `KEEPER pull-up sent` |
| `binderDied()` 回调 | `KEEPER apk died, restarting` → `KEEPER pull-up sent` |
| `startService` 失败 | `KEEPER startService FAILED: ...` |

---

## 四、DesktopPage — 点阵时钟

首个正式 Compose 页面，使用 5×9 点阵（`Canvas.drawRect`）渲染 `HH:mm` 格式时钟。

### 4.1 点阵定义

0-9 每个数字用一个 `int[9][5]` 的布尔矩阵定义：

```
'8':
  0 1 1 1 0
  1 0 0 0 1
  1 0 0 0 1
  1 0 0 0 1
  0 1 1 1 0
  1 0 0 0 1
  1 0 0 0 1
  1 0 0 0 1
  0 1 1 1 0
```

### 4.2 Canvas 渲染

```kotlin
Canvas(modifier = Modifier.size(
    width = dotSize * 5 + gap * 4,   // Dp 直接计算，无 px→dp 二次转换
    height = dotSize * 9 + gap * 8,
)) {
    val dotPx = dotSize.toPx()  // Canvas DrawScope 内单次转换
    val step = dotPx + gap.toPx()
    for (row in 0..8) {
        for (col in 0..4) {
            if (matrix[row][col] == 1) {
                drawRect(
                    topLeft = Offset((col + shift) * step, row * step),
                    size = Size(dotPx, dotPx),
                )
            }
        }
    }
}
```

避免了早期版本的 `toPx() → 算 w/h → toDp() → Modifier.size → Compose 内部再 toPx()` 二次浮点转换。

### 4.3 视觉效果

| 参数 | 值 |
|------|-----|
| 点大小 | `3.dp` |
| 点间隙 | `1.dp`（正方形点之间 1dp 留空） |
| 字符间隙 | `3.dp`（小时两位、分钟两位之间的间隔） |
| 行间隙 | `10.dp`（小时行和分钟行之间） |
| 小时颜色 | `Color.White` |
| 分钟颜色 | `Color(0xFFFA5A00)` 橙色 |
| 位置 | 垂直居中，右侧贴边（`end = 20.dp`） |
| 特殊规则 | 左右两侧数字（小时个位和分钟个位）为 `1` 时，点阵在 5 宽网格内右移一格 |

---

## 五、文件结构

```
app/src/main/
├── AndroidManifest.xml              (LSPosed 元数据 + Service exported)
├── assets/xposed_init               (SubscreenHook 单入口)
│
├── java/top/mlyr/subscreen/
│   ├── SubscreenHook.java           (system_server: 权限+控制+保活, ~457行)
│   ├── SubScreenService.java        (ForegroundService: 生命周期+电池监听+保活握手)
│   ├── MainActivity.kt              (Compose: 背屏控制面板)
│   │
│   ├── presentation/
│   │   ├── ServicePage.kt           (应用页抽象)
│   │   ├── ServicePageManager.kt    (应用页调度)
│   │   ├── OverlayPage.kt           (通知页抽象)
│   │   ├── OverlayPageManager.kt    (通知页调度)
│   │   └── HostPresentation.kt      (Presentation + LifecycleOwner)
│   │
│   └── service/
│       ├── servicepage/
│       │   └── DesktopPage.kt       (Compose 点阵时钟)
│       └── overlaypage/
│           └── Charging.kt          (Lottie 充电动画)
│
└── res/values/
    └── arrays.xml                   (LSPosed scope: android)
```

---

## 六、背屏控制能力汇总

| 权力 | 实现 | 层级 |
|------|------|------|
| **唤醒** | `PMS$BinderService.wakeUpWithDisplayId(1)` | PMS 顶层 |
| **息屏** | `PMS$BinderService.goToSleepWithDisplayId(1)` | PMS 顶层 |
| **防息屏** | `FLAG_KEEP_SCREEN_ON` | Window 层 |
| **亮度调节** | `ServiceManager.getService("display")` → `transact(16777200)` | DisplayManager Binder |
| **亮度查询** | `transact(16777202)` 返回 4 float, [3]=current | DisplayManager Binder |
| **自动亮度开关** | `Settings.Secure.sub_display_screen_brightness_mode` + `transact(16777214)` | Settings + Binder |
| **进程保活** | `Binder.linkToDeath` 内核级回调 → `startService` | Binder 驱动 |
| **页面管理** | `PageManager.switchTo()` 顺序调度 | 框架层 |

---

## 七、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
# 首次安装或 SubscreenHook.java 修改后:
adb reboot
# 仅 App 层变更:
adb shell "am force-stop top.mlyr.subscreencenter; am start -n top.mlyr.subscreencenter/top.mlyr.subscreen.MainActivity"
```

---

## 八、已知问题

### 8.1 PMS 实例捕获依赖用户行为

`SubscreenHook` 通过 Hook `PMS.handleDualScreenCoverEvent` 的首次触发来捕获 PMS 单例。从 `handleLoadPackage("android")` 到首次背屏事件之间存在真空窗口——期间电源/亮度控制失效。Boot pull-up 已在 `handleLoadPackage` 中独立实现，不受此限制。

### 8.2 Stopped State 限制

应用安装或强制停止后首次 `startService` 被 AMS 静默拒绝。开机后需手动点开一次 App 解除 stopped 状态。之后所有保活逻辑完全自动。

### 8.3 电源键息屏无法阻止

需 SleepToken + DreamService + platform 签名，权限不可达。`FLAG_KEEP_SCREEN_ON` 仅挡 PMS 超时策略，不挡硬件按键。详细探索记录见 `develop_for_aod.md`。
