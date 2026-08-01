# SubDashboard v7 — 事件驱动状态机架构

## 概述

v7 是一次架构层面的重构。此前背屏系统没有统一的状态管理——四个布尔字段（`overlayActive`、`overlayStandaloneMode`、`chargingNotified`、`chargingFromSleep`）散落在 SubscreenHook、HostPresentation、SubScreenService 三处，通过广播和字段读写作"绳结式通信"。v7 引入 `RearDisplayStateMachine` 作为唯一的状态裁决中心，所有页面创建销毁、显示电源控制、事件路由均由状态机统一调度。

---

## 一、设计目标

| 原则 | 含义 |
|---|---|
| **事件驱动** | 所有 IPC、用户手势、系统回调最终统一转换为 Event，输入状态机 |
| **唯一裁决** | `RearDisplayStateMachine` 是唯一允许修改 Display 状态和页面生命周期的对象 |
| **页面隔离** | ServicePage 不知道 Overlay 是否存在；OverlayPage 不知道 Service 是否存在 |
| **页面不控电源** | 页面不得调用 screenOn/screenOff，只能向状态机请求 |

参考设计文档：`development_important_v7.md`

---

## 二、四种逻辑状态

```
OFF
  Display = OFF | Service = null | Overlay = null

OVERLAY_ONLY
  Display = ON  | Service = null | Overlay > 0

SERVICE_ONLY
  Display = ON  | Service != null | Overlay = 0

OVERLAY_ON_SERVICE
  Display = ON  | Service != null | Overlay > 0
```

### 状态转移表

| 当前状态 | 事件 | 下一状态 | 动作 |
|---|---|---|---|
| OFF | UserDoubleClick | SERVICE_ONLY | ScreenOn → CreateService |
| OFF | OverlayRequest | OVERLAY_ONLY | ScreenOn → CreateOverlay |
| OVERLAY_ONLY | OverlayFinished | OFF | DestroyOverlay → ScreenOff |
| OVERLAY_ONLY | UserDoubleClick | OVERLAY_ON_SERVICE | CreateService |
| SERVICE_ONLY | OverlayRequest | OVERLAY_ON_SERVICE | CreateOverlay |
| SERVICE_ONLY | UserDoubleClick | OFF | DestroyService → ScreenOff |
| SERVICE_ONLY | ServiceTimeout | OFF | DestroyService → ScreenOff |
| OVERLAY_ON_SERVICE | OverlayFinished | SERVICE_ONLY | DestroyOverlay |
| OVERLAY_ON_SERVICE | UserDoubleClick | OFF | DestroyOverlay → DestroyService → ScreenOff |
| OVERLAY_ON_SERVICE | ServiceTimeout | OFF | DestroyOverlay → DestroyService → ScreenOff |

---

## 三、事件定义

```kotlin
sealed class Event {
    data object UserDoubleClick : Event()            // 用户双击背屏
    data class OverlayRequest(                       // 请求显示通知
        val page: OverlayPage,
        val durationMs: Long = 4000L
    ) : Event()
    data object OverlayFinished : Event()            // 通知动画结束
    data object ServiceTimeout : Event()             // Service 超时(暂未实现)
}
```

### 事件来源

| 事件 | 来源 | 触发条件 |
|---|---|---|
| `UserDoubleClick` | SubscreenHook 拦截系统 `goToSleepWithDisplayId(reason=6)` 和 `wakeUpWithDisplayId(reason=6)` 后广播 relay | 用户双击背屏 |
| `OverlayRequest` | SubScreenService 电池广播 `ACTION_BATTERY_CHANGED`（充电状态） | 充电器接入、电量变化 |
| `OverlayFinished` | 状态机内部 Handler 超时 | Overlay 显示 4 秒后 |
| `ServiceTimeout` | 状态机内部（暂为 no-op） | 待实现 |

---

## 四、文件变更详情

### 4.1 新增文件

#### `RearDisplayStateMachine.kt`

**包**: `top.mlyr.subscreen.presentation`

唯一的状态裁决中心。持有 `Handler(Looper.getMainLooper())` 用于 overlay 超时管理。

**关键方法**:
- `transition(event: Event)` — 入口，根据当前状态和事件查转移表，执行对应 Action
- `screenOn()` / `screenOff()` — 发送 WAKE/SLEEP 广播（reason=5，由 SubscreenHook 放行）
- `showService(page)` / `dismissService()` — 通过 HostPresentation 创建/销毁 ServicePage
- `showOverlay(page, duration)` / `dismissOverlay()` — 通过 HostPresentation 创建/销毁 OverlayPage，管理超时定时器

**构造参数**:
```kotlin
class RearDisplayStateMachine(
    ctx: Context,                   // 用于发送 WAKE/SLEEP 广播
    host: HostPresentation,         // 用于创建/销毁页面
    homePageSupplier: (Display) -> ServicePage  // 桌面页工厂
)
```

#### `BackgroundLayer.kt`

**包**: `top.mlyr.subscreen.presentation`

```kotlin
fun createBackgroundLayer(context: Context): FrameLayout {
    return FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
```

永远存活在最底层的全屏黑底，不接受任何交互。解决 OVERLAY_ONLY → OFF 过渡期间无内容渲染导致的白屏闪烁。

### 4.2 修改文件

#### `HostPresentation.kt`

**删除**:
- `overlayStandaloneMode` 字段
- `enableOverlayStandaloneMode()` / `disableOverlayStandaloneMode()`
- 旧 `setupAndShow(page)` 方法

**新增**:
- `setup()` — 仅 show Presentation 窗口 + 设 lifecycle=STARTED，不创建 ServicePage
- `createAndShowServicePage(page)` — 注册 ServicePage 到 appLayer，屏幕 ON 时 lifecycle→RESUMED
- `removeServicePage()` — 通过 `ServicePageManager.clear()` 销毁 ServicePage，lifecycle→STARTED
- `showOverlayPage(page)` / `dismissOverlayPage(id)` — 委托 OverlayPageManager

**View 层级**（`onCreate` 中构建）:
```
Presentation (window.setBackgroundDrawable = ColorDrawable(BLACK))
  └── root FrameLayout
       ├── backgroundLayer (BLACK, non-interactive, permanent)
       ├── appLayer (ServicePage, 由 ServicePageManager 管理)
       └── overlayLayer (OverlayPage, 由 OverlayPageManager 管理)
```

**displayListener 简化**: 移除所有 `overlayStandaloneMode` 分支判断，仅负责 lifecycle 推拉和 `onDisplayStateChanged` 通知。

#### `SubScreenService.java`

**删除的字段和方法**:
- `chargingNotified`、`chargingFromSleep`、`chargingDismissRunnable`
- `notifyOverlayStatus()`、`sendKeeperBinder()` 调用
- `OVERLAY_EXIT_STANDALONE` 广播接收器
- 所有 4 秒定时器管理逻辑
- `createPresentation()` 中的 `setupAndShow(new DesktopPage())`

**新增**:
- `RearDisplayStateMachine stateMachine` 字段
- `userDoubleClickReceiver` — 接收 `EVENT_USER_DOUBLE_CLICK` 广播 → `stateMachine.transition(UserDoubleClick)`
- `initStateMachine()` — 创建 HostPresentation → `setup()` → 创建状态机（传入 DesktopPage 工厂）

**电池接收器重构**: 不再维护充电状态，每次 `ACTION_BATTERY_CHANGED` 中检测到充电即 `stateMachine.transition(OverlayRequest)`. 状态机自行处理重复事件（在 OVERLAY_ONLY/OVERLAY_ON_SERVICE 状态下再收到 OverlayRequest 为 no-op）。

#### `SubscreenHook.java`

**删除**:
- `overlayActive` 字段
- `OVERLAY_STATUS` 广播处理
- `sendBlockedDismiss()` 方法

**新增**:
- `relayUserDoubleClick()` — 发送 `EVENT_USER_DOUBLE_CLICK` 广播
- `wakeUpWithDisplayId` Hook — 拦截系统双击唤醒（`reason==6 && displayId==1`），block 原调用，relay UserDoubleClick

**Hook 变化**:
| Hook | 之前 | v7 |
|---|---|---|
| `goToSleepWithDisplayId` | 仅 `overlayActive==true` 时拦截，发 `OVERLAY_EXIT_STANDALONE` | 无条件拦截 `reason==6 && displayId==1`，发 `EVENT_USER_DOUBLE_CLICK` |
| `wakeUpWithDisplayId` | 不存在 | 新增：拦截 `reason==6 && displayId==1`，发 `EVENT_USER_DOUBLE_CLICK` |
| 我们自己的 power 调用 (reason=5) | 通过（不拦截） | 通过（不拦截），无变化 |

**关键设计**: 所有对 back display (displayId=1) 的系统双击手势（reason=6）均被拦截，转为 `UserDoubleClick` event 交给状态机裁决。状态机的决定（可能需要 SLEEP）通过 reason=5 重新调用 PMS——reason=5 不被 Hook 拦截，形成闭环。

#### `ServicePageManager.kt`

**新增**: `clear()` 方法 — 调用当前页面 `onDetach()` → `removeAllViews()` → 置空 `currentId`

#### `OverlayPageManager.kt`

**删除**: `setStandaloneMode()` 方法及 `Color` import — 独立模式的黑底遮罩改为 `BackgroundLayer` 承担

---

## 五、关键架构决策

### 5.1 为何 STATE 不能在 Hook 进程（system_server）中

Hook 运行在 system_server，状态机运行在 App 进程。如果状态在 Hook 侧，每次状态变化都需要跨进程同步广播——与 v7 设计理念"唯一裁决"相悖。当前方案：Hook 只做 relay（拦截系统事件 → 转换为内部 Event），不持有任何状态。状态机做所有决策。

### 5.2 为何必须 Hook `wakeUpWithDisplayId`（不仅 `goToSleepWithDisplayId`）

屏幕 OFF 时用户双击，系统走 `wakeUpWithDisplayId` 唤醒背屏。若不拦截：
- 屏幕被系统唤醒（状态机不知情）
- 屏幕 ON 但 Service=null → 用户看到黑屏
- 无法实现 OFF → SERVICE_ONLY 的自动创建 Service

拦截后：block 系统唤醒 → relay UserDoubleClick → 状态机 OFF→SERVICE_ONLY → 自己发 WAKE(reason=5) + CreateService。

### 5.3 为何 `setup()` 只设 lifecycle=STARTED 而非 RESUMED

`setup()` 创建 Presentation 窗口时不创建 ServicePage。若 lifecycle=RESUMED，`DesktopPage.PixelClock` 的 `repeatOnLifecycle(RESUMED)` 立即启动时钟渲染——但此时 ComposeView 不在 view tree 中，浪费 CPU 且无意义。仅当 ServicePage 被 `createAndShowServicePage` 创建且屏幕 ON 时，才推 RESUME。

### 5.4 BackgroundLayer 的设计意图

- **永不销毁**：从 `onCreate` 添加到 root，直到 `dismiss()` 才移除
- **不接受输入**：`isClickable=false`、`isFocusable=false`，点击穿透到 overlayLayer
- **解决窗口期闪烁**：任意 overlay 消失到屏幕熄灭之间的 ~100ms，BackgroundLayer 保持黑色渲染

---

## 六、后续开发注意事项

### 6.1 新增 Overlay 类型

1. 实现 `OverlayPage` 子类（参考 `Charging.kt`）
2. 在对应的事件源中发送 `OverlayRequest(page, durationMs)` 给状态机
3. **不需要**修改状态转移表

### 6.2 新增 ServicePage

1. 实现 `ServicePage` 子类
2. **必须实现 `onDetach()` 释放所有资源**（HandlerThread、传感器、DisplayListener 等）
3. 如果是 Compose 页面，`createView` 返回的 `ComposeView` 应使用 `DisposeOnDetachedFromWindow` 策略
4. 更新 `homePageSupplier` 或在运行时通过状态机 `showService()` 传入

### 6.3 Service 超时

当前 `startServiceTimeout()` 是 no-op。实现时应在状态机内维护一个 Handler 超时，到期时 `transition(ServiceTimeout)`。超时应在 `onDisplayStateChanged(true)` 时重置。

### 6.4 状态机线程安全

所有 `transition()` 调用来自主线程（广播 onReceive、Handler 回调），无需加锁。若将来从其他线程调用，需确保通过 `handler.post` 路由到主线程。

### 6.5 Hook 的 `serviceCtx` 空窗期

`serviceCtx` 在 `registerCommandReceiver` 中初始化（PMS 捕获后 2s）。开机后 2s 内的双击 relay 会静默丢弃（`serviceCtx == null` 时 `relayUserDoubleClick` 直接 return）。实际影响极小（用户不会在 2s 内双击），但需知悉此限制。

### 6.6 `homePageSupplier` 每次创建新实例

`OFF → SERVICE_ONLY` 时 `homePageSupplier(display)` 被调用，创建新的 `DesktopPage` 实例。若 DesktopPage 持有需保持的状态（如当前页面、滚动位置），应在外部维护而非依赖 ServicePage 实例持久化。

### 6.7 充电期间电量变化

电池广播每次 level 变化都触发 `OverlayRequest`。在 `OVERLAY_ONLY` / `OVERLAY_ON_SERVICE` 状态下重复请求被状态机忽略（no-op）。如需实时更新 overplay 中的电量百分比，应另辟通道直接更新已显示的 Charging 实例的 text run。

---

## 七、已知问题

| # | 严重度 | 描述 |
|---|--------|------|
| 1 | LOW | `Charging.kt` 中 Rive 文本 polling Runnable 在 overlay dismiss 后未取消，泄漏最多 5 秒 |
| 2 | LOW | `SimpleDateFormat` 在 `DesktopPage` 中每 500ms 创建新实例，可 hoist 为 companion object |
| 3 | LOW | `SubscreenHook.sendToApk()` 为死代码，从未被调用 |
| 4 | INFO | `ServiceTimeout` 未实现，处于 OFF→SERVICE_ONLY→...→OFF 中 Service 永不自动超时 |
| 5 | INFO | 暂无前台应用禁用双击手势的集成（`MiuiSubscreenDoubleTapGesture` 有 `PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE` 黑名单，但我们未接入） |

---

## 八、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug --no-configuration-cache
# SubscreenHook.java 改动后需要 adb reboot
# 仅 App 层改动：am force-stop top.mlyr.subscreencenter + am start
```

---

## 九、源文件索引

| 文件 | 行数 | 角色 |
|---|---|---|
| `presentation/RearDisplayStateMachine.kt` | ~170 | 状态机核心 |
| `presentation/HostPresentation.kt` | ~145 | Presentation 窗口 + 页面生命周期 |
| `presentation/ServicePage.kt` | ~12 | ServicePage 抽象基类 |
| `presentation/ServicePageManager.kt` | ~42 | ServicePage 调度器 |
| `presentation/OverlayPage.kt` | ~11 | OverlayPage 抽象基类 |
| `presentation/OverlayPageManager.kt` | ~38 | OverlayPage 调度器 |
| `presentation/BackgroundLayer.kt` | ~17 | 永久黑底层 |
| `SubscreenHook.java` | ~570 | system_server Hook: 权限 + 电源 + 双击 relay |
| `SubScreenService.java` | ~120 | 事件源: 电池→OverlayRequest, 广播→UserDoubleClick |
| `MainActivity.kt` | ~270 | Compose 控制面板 |
| `service/servicepage/DesktopPage.kt` | ~260 | 默认 ServicePage: 点阵时钟 |
| `service/servicepage/DashboardPage.kt` | ~328 | 监控仪表盘(备用) |
| `service/overlaypage/Charging.kt` | ~47 | 充电 Overlay: Rive 动画 |

---

## 十、v7.1 补充：系统熄屏事件感知（displayListener + 意图 flag）

### 背景

v7 原设计依赖 Hook 拦截 `goToSleepWithDisplayId` / `wakeUpWithDisplayId`（reason=6）来 relay 双击事件。但反编译确认：**超时息屏走 `PMS.dozePowerGroupLocked`，电源键息屏走 `PMS.goToSleepInternal`，二者均不经过 `BinderService`**，Hook 完全无法感知。导致系统超时/电源键熄屏后，状态机 `currentState` 与 hook 侧 `cachedState` 一起停留在过期值（如 `SERVICE_ONLY`），仅靠"Presentation 窗口存活 + lifecycle 自愈"兜底——大部分场景侥幸自洽，但存在具体缺口（超时后插电，`SERVICE_ONLY → OverlayRequest` 不 `screenOn()`，充电动画被不可见地吞掉）。

### 方案

`HostPresentation.displayListener` 是唯一能覆盖**三类熄屏**（双击 / 超时 / 电源键）的统一检测点。引入意图 flag 区分"我们发起的 sleep"与"系统发起的 sleep"。

### 代码变更

#### `presentation/RearDisplayStateMachine.kt`

新增两个私有字段：

```kotlin
private var pendingScreenOff = false   // 我们发起 sleep 的意图标记
private var skipSleep = false          // 系统已熄屏时跳过实际 sleep 广播
```

`screenOff()` 先置意图标记再广播：

```kotlin
private fun screenOff() {
    if (skipSleep) return
    pendingScreenOff = true
    ctx.sendBroadcast(Intent("top.mlyr.subscreen.SLEEP"))
}
```

新增系统熄屏入口：

```kotlin
fun handleDisplayOff() {
    if (pendingScreenOff) {
        pendingScreenOff = false
        return
    }
    cancelOverlayTimeout()
    skipSleep = true
    when (currentState) {
        State.OVERLAY_ONLY -> transition(Event.OverlayFinished)
        State.SERVICE_ONLY -> transition(Event.ServiceTimeout)
        State.OVERLAY_ON_SERVICE -> transition(Event.ServiceTimeout)
        State.OFF -> {}
    }
    skipSleep = false
}
```

#### `presentation/HostPresentation.kt`

新增回调属性，displayListener 在屏幕 ON→OFF 时触发：

```kotlin
var onDisplayOffCallback: Runnable? = null

// displayListener.onDisplayChanged 中，else 分支（屏幕熄灭）:
} else {
    lifecycleRegistry.currentState = Lifecycle.State.STARTED
    onDisplayOffCallback?.run()
}
```

#### `SubScreenService.java`

状态机创建后接线：

```java
presentation.setOnDisplayOffCallback(stateMachine::handleDisplayOff);
```

### 状态闭环

```
我们的 sleep：screenOff() → pendingScreenOff=true → SLEEP → 屏幕 OFF
               → displayListener → handleDisplayOff() → 清 flag → return ✓

系统超时/电源键：屏幕 OFF → displayListener → handleDisplayOff()
                 → pendingScreenOff=false（非我们发起）
                 → cancelOverlayTimeout + skipSleep=true
                 → transition(ServiceTimeout) → screenOff(跳过) → state=OFF
                 → STATE_SYNC → hook cachedState=OFF ✓
```

下次双击唤醒：hook 见 `cachedState == OFF` → relay UserDoubleClick → 状态机 `OFF → SERVICE_ONLY`（screenOn + 重建 DesktopPage）。

### 已知代价

- 超时/电源键后服务页被销毁（`ServiceTimeout → OFF → dismissService()`），下次唤醒需重建 `DesktopPage`（约 50-100ms，落在背光 ramp-up 窗口内）。
- 若将来介意重建延迟，可将 `SERVICE_ONLY` 的系统熄屏改为"仅同步状态、不销毁页面"的轻量路径。当前先走完整 OFF 保证模型干净。
- 此改动纯 App 层，不涉及 `SubscreenHook.java`，无需 reboot，仅 `force-stop` + 重启 Service 即可生效。
