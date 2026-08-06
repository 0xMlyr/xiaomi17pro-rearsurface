# 背屏状态机 — 完整状态转移测试矩阵

> **⚠️ 状态标记（2026-08-06）**：本文基于 **6 态模型（v8）**，且依赖 `mainOn = HostPresentation.isMainScreenOn` 输入；当前代码为 **7 态**（新增 `BUSINESS_SERVICE`）且已**取消主屏 Display.state 依赖**、改由 Keyguard 解锁态驱动。本文矩阵仅作历史参考，当前转移语义以 `docs/ref/REFERENCE.md` 为准。

> 基于 `RearDisplayStateMachine.kt` 当前代码（六态模型 v8）。  
> `hDO+` = 系统超时/电源键导致背屏熄，主屏仍 ON。  
> `hDO-` = 电源键导致双熄，主屏 OFF。  
> `mainOn` = `HostPresentation.isMainScreenOn`。

---

## 符号说明

| 符号 | 含义 |
|---|---|
| `→` | 下一状态 |
| `✓` | 该操作执行 |
| `—` | 该操作不执行 |
| `∧` | 条件"且" |

---

## 一、transition() — 显式事件

### 1.1 OFF

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| UserDoubleClick | **SERVICE_ONLY** | ✓ | — | — | — | ✓ | — | — | — |
| OverlayRequest ∧ mainOn | **OVERLAY_ON_GESTURE** | ✓ | — | ✓ | — | — | — | ✓ | — |
| OverlayRequest ∧ !mainOn | **OVERLAY_ONLY** | ✓ | — | — | — | — | — | ✓ | — |
| MainScreenOn | **GESTURE_MODE** | ✓ | — | ✓ | — | — | — | — | — |

### 1.2 OVERLAY_ONLY

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| OverlayFinished ∧ mainOn | **GESTURE_MODE** | — | — | ✓ | — | — | — | — | ✓ |
| OverlayFinished ∧ !mainOn | **OFF** | — | ✓ | — | — | — | — | — | ✓ |
| UserDoubleClick | **OVERLAY_ON_SERVICE** | — | — | — | — | ✓ | — | — | — |
| MainScreenOn | **OVERLAY_ON_GESTURE** | — | — | ✓ | — | — | — | — | — |
| MainScreenOff | **OFF** | — | ✓ | — | — | — | — | — | ✓ |

### 1.3 SERVICE_ONLY

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| OverlayRequest | **OVERLAY_ON_SERVICE** | — | — | — | — | — | — | ✓ | — |
| UserDoubleClick ∧ mainOn | **GESTURE_MODE** | — | — | ✓ | — | — | ✓ | — | — |
| UserDoubleClick ∧ !mainOn | **OFF** | — | ✓ | — | — | — | ✓ | — | — |
| ServiceTimeout ∧ mainOn | **GESTURE_MODE** | — | — | ✓ | — | — | ✓ | — | — |
| ServiceTimeout ∧ !mainOn | **OFF** | — | ✓ | — | — | — | ✓ | — | — |
| MainScreenOn | — | — | — | — | — | — | — | — | — |
| MainScreenOff | — | — | — | — | — | — | — | — | — |

### 1.4 OVERLAY_ON_SERVICE

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| OverlayFinished | **SERVICE_ONLY** | — | — | — | — | — | — | — | ✓ |
| UserDoubleClick ∧ mainOn | **GESTURE_MODE** | — | — | ✓ | — | — | ✓ | — | ✓ |
| UserDoubleClick ∧ !mainOn | **OFF** | — | ✓ | — | — | — | ✓ | — | ✓ |
| ServiceTimeout ∧ mainOn | **GESTURE_MODE** | — | — | ✓ | — | — | ✓ | — | ✓ |
| ServiceTimeout ∧ !mainOn | **OFF** | — | ✓ | — | — | — | ✓ | — | ✓ |

### 1.5 GESTURE_MODE

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| UserDoubleClick | **SERVICE_ONLY** | — | — | — | ✓ | ✓ | — | — | — |
| OverlayRequest | **OVERLAY_ON_GESTURE** | — | — | — | — | — | — | ✓ | — |
| MainScreenOff | **OFF** | — | ✓ | — | ✓ | — | — | — | — |

### 1.6 OVERLAY_ON_GESTURE

| 事件 | 下一状态 | screenOn | screenOff | showGestureLayer | dismissGestureLayer | showService | dismissService | showOverlay | dismissOverlay |
|---|---|---|---|---|---|---|---|---|---|
| OverlayFinished | **GESTURE_MODE** | — | — | — | — | — | — | — | ✓ |
| UserDoubleClick | **OVERLAY_ON_SERVICE** | — | — | — | ✓ | ✓ | — | — | — |
| MainScreenOff | **OFF** | — | ✓ | — | ✓ | — | — | — | ✓ |

---

## 二、handleDisplayOff() — 系统主动熄屏

> 触发条件：背屏熄、不是我们发起的（`pendingScreenOff == false`）。
> 通过 `isMainScreenOn` 区分 hDO+（超时，主屏仍 ON）与 hDO-（电源键，主屏 OFF）。

### 2.1 GESTURE_MODE

| 分支 | 条件 | 下一状态 | wake(screenOn) | showGestureLayer | dismissGestureLayer | dismissOverlay | dismissService | 说明 |
|---|---|---|---|---|---|---|---|---|
| hDO+ | mainOn | **GESTURE_MODE** | ✓ | — | — | — | — | 超时后自唤醒，手势保持 |
| hDO- | !mainOn | **OFF** | — | — | ✓ | — | — | 电源键双熄 |

### 2.2 OVERLAY_ON_GESTURE

| 分支 | 条件 | 下一状态 | wake(screenOn) | showGestureLayer | dismissGestureLayer | dismissOverlay | dismissService |
|---|---|---|---|---|---|---|---|
| hDO+ | mainOn | **OVERLAY_ON_GESTURE** | ✓ | — | — | — | — |
| hDO- | !mainOn | **OFF** | — | — | ✓ | ✓ | — |

### 2.3 OVERLAY_ONLY

| 分支 | 条件 | 下一状态 | wake | showGestureLayer | dismissGestureLayer | dismissOverlay | dismissService |
|---|---|---|---|---|---|---|---|
| hDO+ | mainOn | **OVERLAY_ON_GESTURE** | ✓ | ✓ | — | — | — |
| hDO- | !mainOn | **OFF** | — | — | — | ✓ | — |

### 2.4 SERVICE_ONLY

| 分支 | 条件 | 下一状态 | wake | showGestureLayer | dismissGestureLayer | dismissOverlay | dismissService |
|---|---|---|---|---|---|---|---|
| hDO+ | mainOn | **GESTURE_MODE** | — | ✓ | — | — | ✓ |
| hDO- | !mainOn | **OFF** | — | — | — | — | ✓ |

### 2.5 OVERLAY_ON_SERVICE

| 分支 | 条件 | 下一状态 | wake | showGestureLayer | dismissGestureLayer | dismissOverlay | dismissService |
|---|---|---|---|---|---|---|---|
| hDO+ | mainOn | **GESTURE_MODE** | — | ✓ | — | ✓ | ✓ |
| hDO- | !mainOn | **OFF** | — | — | — | ✓ | ✓ |

### 2.6 OFF

| 分支 | 条件 | 下一状态 | 说明 |
|---|---|---|---|
| — | — | **OFF** | no-op，已经是 OFF |

---

## 三、Hook 侧行为

### 3.1 goToSleepWithDisplayId（系统双击 sleep）

```java
if (displayId == 1 && reason == 6) {
    if (!"OFF".equals(cachedState)) {
        param.setResult(null);   // 所有活跃态阻断系统 sleep
    }
    relayUserDoubleClick();      // 总是 relay
}
```

我们的 `screenOff()` 用 reason=5，不受拦截。

### 3.2 wakeUpWithDisplayId（系统双击 wake）

```java
if (displayId == 1 && reason == 6) {
    if ("OFF".equals(cachedState)) {
        relayUserDoubleClick();   // 仅 OFF 时 relay（用户意图唤醒）
    }
}
```

---

## 四、快速验证路径

按顺序走一遍六态闭环：

| # | 操作 | 预期 | 验证点 |
|---|---|---|---|
| 1 | 主屏亮起 | OFF → **GESTURE_MODE** | 背屏黑亮，文字 "GESTURE" |
| 2 | 双击背屏 | GESTURE_MODE → **SERVICE_ONLY** | 点阵时钟显示，无屏闪 |
| 3 | 等系统超时 | SERVICE_ONLY → **GESTURE_MODE** | 超时后自动回 "GESTURE"（hDO+） |
| 4 | 双击背屏 | GESTURE_MODE → **SERVICE_ONLY** | 时钟恢复 |
| 5 | 按电源键 | SERVICE_ONLY → **OFF** | 双熄（hDO-） |
| 6 | 主屏亮起 + 插充电器 | OFF → **OVERLAY_ON_GESTURE** | 充电动画 + "GESTURE" 底层可见（mainOn=true） |
| 7 | 等 4s | OVERLAY_ON_GESTURE → **GESTURE_MODE** | 动画消失，纯 "GESTURE" |

---

*生成时间 2026-08-02，基于 `RearDisplayStateMachine.kt` @ v8。*
