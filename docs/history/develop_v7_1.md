v7.1 补充：系统熄屏事件感知（displayListener + 意图 flag）

> **⚠️ 状态标记（2026-08-06）**：本文的 `pendingScreenOff` / `skipSleep` 双布尔 flag 已被 v10.2 的 `SleepIntent { NONE, OWNED, PROCESSING }` 单一枚举取代（见 `docs/ref/REFERENCE.md`）。`displayListener` 作为三类熄屏统一检测点的结论仍有效。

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
