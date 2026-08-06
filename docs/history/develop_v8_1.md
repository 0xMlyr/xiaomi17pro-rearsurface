# v8.1 状态机设计 — Keyguard 解锁状态驱动

> **⚠️ 状态标记（2026-08-06）**：本文描述 v8.1 的 **6 态**模型，已被 v10.2 的 **7 态**（新增 `BUSINESS_SERVICE` 业务占用态）取代。本文的 Keyguard 驱动思想与 `euP` 定义仍有效，但完整转移表与事件以 `develop_v10_2.md` / `docs/ref/REFERENCE.md` 为准。

## 核心设计决策

**取消对主屏 Display.state 的依赖。取消对电源按键事件的感知。状态机唯一的"主屏意图"输入信号是 AOSP Keyguard 解锁状态。**

### 为什么这能解决所有问题

Keyguard 锁定状态天然吸收了所有导致主屏状态剧烈波动的中间环节：

| 场景 | 主屏物理状态 | Keyguard 状态 | 状态机判定 |
|---|---|---|---|
| 充电器接入，屏幕亮起 | ON | **锁定** | 用户未使用主屏 |
| 拿起手机，DOZE 指纹引导 | DOZE | **锁定** | 用户未使用主屏 |
| 电源键按下，AOD 显示 | DOZE | **锁定** | 用户未使用主屏 |
| 指纹/人脸/密码解锁 | ON | **解锁** | 用户正在使用主屏 |
| 解锁后无操作，屏幕自然熄灭至 OFF | OFF | **解锁**（短窗口）| 用户仍在 |
| 锁屏超时到，Keyguard 真正锁定 | OFF | **锁定** | 用户已离开 |
| 电源键锁屏 | OFF→DOZE | **锁定** | 用户意图离开 |
| 解锁后立即电源键再立即解锁 | ON | **解锁** | 用户持续使用 ✓ |

无论主屏经历了多少种 ON→DOZE→DOZE_SUSPEND→OFF 的复合路径——AOD 时钟、指纹动画、姿态检测、充电亮屏——只要 Keyguard 还未解锁，对背屏状态机而言就只有一个语义：**用户还没有开始使用主屏**。

### 输入信号定义

```
isUserPresent = true  ↔  Keyguard 已解锁，用户正在使用设备
isUserPresent = false ↔  Keyguard 锁定中，用户未使用
```

通过 `KeyguardManager.isKeyguardLocked()` 实时查询，配合 `ACTION_USER_PRESENT` 广播刷新缓存。

---

## 状态（六态）

```
OFF                  — 背屏熄，用户未使用主屏
OVERLAY_ONLY         — 背屏亮，叠加通知，用户未使用主屏
SERVICE_ONLY         — 背屏亮，服务页全屏
OVERLAY_ON_SERVICE   — 服务页 + 叠加通知
GESTURE_MODE         — 背屏亮（纯黑 OLED），手势活跃，用户正在使用主屏
OVERLAY_ON_GESTURE   — 手势层 + 叠加通知叠加
```

---

## 事件

| 事件 | 来源 | 含义 |
|---|---|---|
| `UserDoubleClick` | system_server Hook relay | 用户双击背屏 |
| `OverlayRequest` | 电池插拔 / 通知到达 | 请求短暂叠加通知 |
| `OverlayFinished` | 状态机内部 4 秒超时 | 叠加通知结束 |
| `ServiceTimeout` | 状态机内部（占位） | 服务页超时 |
| `UserPresent` | ACTION_USER_PRESENT 广播 | 用户解锁进入系统 |
| `UserAway` | Keyguard 锁定检测 | 用户锁定或离开 |

`isUserPresent` 在每个转移决策中作为只读环境上下文被消费。

---

## transition() 状态转移表

### OFF

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| UserDoubleClick | — | **SERVICE_ONLY** | screenOn + showService |
| OverlayRequest | `isUserPresent` | **OVERLAY_ON_GESTURE** | screenOn + showGestureLayer + showOverlay |
| OverlayRequest | `!isUserPresent` | **OVERLAY_ONLY** | screenOn + showOverlay |
| UserPresent | — | **GESTURE_MODE** | screenOn + showGestureLayer |

### OVERLAY_ONLY

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| OverlayFinished | `isUserPresent` | **GESTURE_MODE** | dismissOverlay + showGestureLayer |
| OverlayFinished | `!isUserPresent` | **OFF** | dismissOverlay + screenOff |
| UserDoubleClick | — | **OVERLAY_ON_SERVICE** | showService |
| UserPresent | — | **OVERLAY_ON_GESTURE** | showGestureLayer |
| UserAway | — | **OFF** | dismissOverlay + screenOff |

### SERVICE_ONLY

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| OverlayRequest | — | **OVERLAY_ON_SERVICE** | showOverlay |
| UserDoubleClick | `isUserPresent` | **GESTURE_MODE** | dismissService + showGestureLayer |
| UserDoubleClick | `!isUserPresent` | **OFF** | dismissService + screenOff |
| ServiceTimeout | `isUserPresent` | **GESTURE_MODE** | dismissService + showGestureLayer |
| ServiceTimeout | `!isUserPresent` | **OFF** | dismissService + screenOff |
| UserPresent | — | — | no-op |
| UserAway | — | — | no-op（用户在服务页内继续使用背屏） |

### OVERLAY_ON_SERVICE

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| OverlayFinished | — | **SERVICE_ONLY** | dismissOverlay |
| UserDoubleClick | `isUserPresent` | **GESTURE_MODE** | dismissAll + showGestureLayer |
| UserDoubleClick | `!isUserPresent` | **OFF** | dismissAll + screenOff |
| ServiceTimeout | `isUserPresent` | **GESTURE_MODE** | dismissAll + showGestureLayer |
| ServiceTimeout | `!isUserPresent` | **OFF** | dismissAll + screenOff |

### GESTURE_MODE

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| UserDoubleClick | — | **SERVICE_ONLY** | dismissGestureLayer + showService |
| OverlayRequest | — | **OVERLAY_ON_GESTURE** | showOverlay |
| UserAway | — | **OFF** | dismissGestureLayer + screenOff |
| UserPresent | — | — | no-op |

### OVERLAY_ON_GESTURE

| 事件 | 条件 | 下一状态 | 动作 |
|---|---|---|---|
| OverlayFinished | — | **GESTURE_MODE** | dismissOverlay |
| UserDoubleClick | — | **OVERLAY_ON_SERVICE** | dismissGestureLayer + showService |
| UserAway | — | **OFF** | dismissAll + screenOff |
| UserPresent | — | — | no-op |

---

## handleDisplayOff() — 系统主动熄屏

背屏熄、非我们发起 → 通过 `powerSleep` flag 和 `isUserPresent` 区分意图：

```
powerSleep = readPowerSleepFlag()    // PMS.goToSleep(reason=4) 写入
forceOff = powerSleep || !isUserPresent
```

| 源态 | forceOff=true（电源键 / 用户已离开） | forceOff=false（超时，用户仍在） |
|---|---|---|
| **GESTURE_MODE** | dismissGestureLayer → OFF | wake + 保持 GESTURE_MODE |
| **OVERLAY_ON_GESTURE** | dismissAll → OFF | wake + 保持 OVERLAY_ON_GESTURE |
| **OVERLAY_ONLY** | dismissOverlay → OFF | wake + showGestureLayer → OVERLAY_ON_GESTURE |
| **SERVICE_ONLY** | dismissService → OFF | dismissService + showGestureLayer → GESTURE_MODE |
| **OVERLAY_ON_SERVICE** | dismissAll → OFF | dismissAll + showGestureLayer → GESTURE_MODE |
| **OFF** | — | — |

---

## 三大工作模式的自然映射

| 用户场景 | Keyguard 状态 | 状态机状态 | 背屏行为 |
|---|---|---|---|
| 双熄静默 | 锁定 | **OFF** | 完全熄灭 |
| 用户解锁使用主屏 | 解锁 | **GESTURE_MODE** / **OVERLAY_ON_GESTURE** | 手势服务激活 |
| 用户双击背屏 | — | **SERVICE_ONLY** / **OVERLAY_ON_SERVICE** | 背屏内容页服务 |

不需要额外的模式切换。解锁那一刻，`UserPresent` 自动将背屏从 OFF 拉入 GESTURE_MODE。锁屏那一刻，`UserAway` 将其收回 OFF。双击在任意态均进入服务页——GESTURE_MODE 和 SERVICE_ONLY 之间的一次双向箭头即可完成"背屏在手势 ↔ 内容之间切换"的全部交互。

---

## 实现方案

### App 端

```kotlin
// SubScreenService 中
private val keyguardManager = getSystemService(KeyguardManager::class.java)

val isUserPresent: Boolean get() = !keyguardManager.isKeyguardLocked()
```

监听解锁广播：

```kotlin
registerReceiver(object : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Intent.ACTION_USER_PRESENT == intent.action) {
            stateMachine?.transition(Event.UserPresent)
        }
    }
}, IntentFilter(Intent.ACTION_USER_PRESENT), RECEIVER_EXPORTED)
```

监听锁屏/离开：定期轮询 `isKeyguardLocked()`，或通过 `ACTION_SCREEN_OFF` 作为保守触发，fallback 查询实际锁定状态。

### Hook 端

不变。`goToSleep(reason=4)` → 写 `subscreen_power_sleep` flag 供给 `handleDisplayOff`。双击拦截规则仍为 `!"OFF"` 通用阻断。

---

## 与之前设计的关键差异

| 维度 | 上一版（v8 初版） | 本版 |
|---|---|---|
| 主屏信号 | `Display.STATE_ON` 枚举 | `Keyguard.isKeyguardLocked()` |
| 事件 | `MainScreenOn` / `MainScreenOff`（2 个新增 Event） | `UserPresent` / `UserAway`（2 个新增 Event） |
| 信号稳定性 | 剧烈波动（DOZE/AOD/充电亮屏） | 稳定 — 仅解锁/锁定两次翻转 |
| 电源键 | 需独立 Hook + Settings flag | Settings flag 仍用于 handleDisplayOff 精确区分 |
| AOD/DOZE 边界 | 需建模 → 混乱 | 不需要 — Keyguard 解锁前统一视为 `!isUserPresent` |
| 复杂度 | 6 个转移分支 + hDO 双重判断 + 时序竞态 | 4 个条件分支，`forceOff` 统一 |

### 关键差异举例

**上一版**：主屏进入 AOD → `Display.state != ON` → `isMainScreenOn = false` → GESTURE_MODE 误判 UserAway 回 OFF → 用户 AOD 期间无法接收手势。

**本版**：主屏 AOD 期间 Keyguard 仍锁定 → `isUserPresent = false` → OFF。**AOD 期间用户确实没有在使用设备——这是正确的。**

---

## 待定

1. `UserAway` 事件的触发：轮询 Keyguard 还是用 `ACTION_SCREEN_OFF` 广播？建议用广播触发 + fallback 查询锁状态确认——屏幕熄至真正锁定间有窗口期，轮询可精确捕获锁定时点。

2. Keyguard 存续期间双击唤醒背屏应该进 SERVICE_ONLY 还是 GESTURE_MODE？当前设计：OFF → UserDoubleClick → SERVICE_ONLY。即用户双击背屏不是为了手势服务，而是直接进入服务页。合理，因为 Keyguard 锁时主屏未被使用，不需要手势。

3. 与 SubscreenHook 的 `cachedState` 同步：新增 `GESTURE_MODE` 和 `OVERLAY_ON_GESTURE` 两个 STATE_SYNC 值。`goToSleepWithDisplayId` 阻断逻辑不变（所有非 OFF 态阻断）。

---

## 附：v8.1 实现版完整状态转移测试矩阵

> 以下内容基于 `RearDisplayStateMachine.kt` **当前实际代码**（含 `gestureEnabled` 门控），供逐条测试。  
> 与设计文档的差异：条件用 `effectiveUserPresent = gestureEnabled && isUserPresent`，而非裸 `isUserPresent`。

### 符号

| 符号 | 含义 |
|---|---|
| `euP` | `effectiveUserPresent`（手势开关开 ∧ 用户已解锁）|
| `gE` | `gestureEnabled`（手势开关状态）|
| `hDO+` | 背屏系统熄屏，`forceOff=false`（超时，用户仍在）|
| `hDO-` | 背屏系统熄屏，`forceOff=true`（电源键 / 用户离开 / 手势关）|
| `sOn / sOff` | screenOn / screenOff（发送 WAKE / SLEEP 广播）|
| `gL+/gL-` | showGestureLayer / dismissGestureLayer |
| `svc+/svc-` | showService / dismissService |
| `ovl+/ovl-` | showOverlay / dismissOverlay |

---

### 一、transition() 事件转移表

#### OFF

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| UserDoubleClick | — | **SERVICE_ONLY** | sOn + svc+ | 背屏亮，显示时钟 |
| OverlayRequest | `euP=true` | **OVERLAY_ON_GESTURE** | sOn + gL+ + ovl+ | 充电动画叠在 "GESTURE" 上方 |
| OverlayRequest | `euP=false` | **OVERLAY_ONLY** | sOn + ovl+ | 充电动画，无手势层 |
| UserPresent | `gE=true` | **GESTURE_MODE** | sOn + gL+ | 显示 "GESTURE" |
| UserPresent | `gE=false` | — | 无操作 | 开关关，忽略解锁 |

#### OVERLAY_ONLY

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| OverlayFinished | `euP=true` | **GESTURE_MODE** | ovl- + gL+ | 动画消失，转手势 |
| OverlayFinished | `euP=false` | **OFF** | ovl- + sOff | 动画消失，背屏熄 |
| UserDoubleClick | — | **OVERLAY_ON_SERVICE** | svc+（保留 overlay）| 时钟 + 动画叠加 |
| UserPresent | `gE=true` | **OVERLAY_ON_GESTURE** | gL+（保留 overlay）| 手势层加入 |
| UserPresent | `gE=false` | — | 无操作 | 忽略解锁 |
| UserAway | — | **OFF** | ovl- + sOff | 动画消失，背屏熄 |

#### SERVICE_ONLY

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| OverlayRequest | — | **OVERLAY_ON_SERVICE** | ovl+（保留服务）| 时钟 + 动画 |
| UserDoubleClick | `euP=true` | **GESTURE_MODE** | svc- + gL+ | 时钟消失，转手势 |
| UserDoubleClick | `euP=false` | **OFF** | svc- + sOff | 时钟消失，背屏熄 |
| ServiceTimeout | `euP=true` | **GESTURE_MODE** | svc- + gL+ | 同上（占位，未实现）|
| ServiceTimeout | `euP=false` | **OFF** | svc- + sOff | 同上 |
| UserPresent / UserAway | — | — | no-op | 服务页内不响应 |

#### OVERLAY_ON_SERVICE

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| OverlayFinished | — | **SERVICE_ONLY** | ovl- | 动画消失，回时钟 |
| UserDoubleClick | `euP=true` | **GESTURE_MODE** | ovl- + svc- + gL+ | 全清，转手势 |
| UserDoubleClick | `euP=false` | **OFF** | ovl- + svc- + sOff | 全清，背屏熄 |
| ServiceTimeout | `euP=true` | **GESTURE_MODE** | ovl- + svc- + gL+ | 同上 |
| ServiceTimeout | `euP=false` | **OFF** | ovl- + svc- + sOff | 同上 |

#### GESTURE_MODE

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| UserDoubleClick | — | **SERVICE_ONLY** | gL- + svc+ | 手势转时钟 |
| OverlayRequest | — | **OVERLAY_ON_GESTURE** | ovl+（保留手势）| "GESTURE" + 动画 |
| UserAway | — | **OFF** | gL- + sOff | 手势层消失，背屏熄 |

#### OVERLAY_ON_GESTURE

| 事件 | 条件 | 下一状态 | 动作 | 结果验证 |
|---|---|---|---|---|
| OverlayFinished | — | **GESTURE_MODE** | ovl-（保留手势）| 动画消失，回 "GESTURE" |
| UserDoubleClick | — | **OVERLAY_ON_SERVICE** | gL- + svc+（保留 overlay）| 手势转时钟 + 动画 |
| UserAway | — | **OFF** | ovl- + gL- + sOff | 全清，背屏熄 |

---

### 二、setGestureEnabled() — 开关切换即时迁移

| 方向 | 源态 | 目标态 | 动作 |
|---|---|---|---|
| **ON→OFF** | GESTURE_MODE | **OFF** | gL- + sOff |
| **ON→OFF** | OVERLAY_ON_GESTURE | **OVERLAY_ONLY** | gL-（保留 overlay）|
| **OFF→ON** | OFF ∧ `isUserPresent` | **GESTURE_MODE** | sOn + gL+ |
| **OFF→ON** | OVERLAY_ONLY ∧ `isUserPresent` | **OVERLAY_ON_GESTURE** | gL+（保留 overlay）|
| 其余 | 其他态 | — | no-op |

注意：OFF→ON 用裸 `isUserPresent`（非 euP），因为此时 gestureEnabled 刚置 true，euP 未及刷新。

---

### 三、handleDisplayOff() — 系统主动熄屏

判据：`forceOff = powerSleep || !effectiveUserPresent`

| 源态 | hDO-（forceOff=true）| hDO+（forceOff=false）|
|---|---|---|
| **GESTURE_MODE** | gL- → **OFF** | wake + 保持 GESTURE_MODE |
| **OVERLAY_ON_GESTURE** | ovl- + gL- → **OFF** | wake + 保持 OVERLAY_ON_GESTURE |
| **OVERLAY_ONLY** | ovl- → **OFF** | wake + gL+ → **OVERLAY_ON_GESTURE** |
| **SERVICE_ONLY** | svc- → **OFF** | svc- + gL+ → **GESTURE_MODE** |
| **OVERLAY_ON_SERVICE** | ovl- + svc- → **OFF** | ovl- + svc- + gL+ → **GESTURE_MODE** |
| **OFF** | — | — |

---

### 四、keepAwake 自动管理

`applyKeepAwake(old, new)`：进出 gesture 族（GESTURE_MODE / OVERLAY_ON_GESTURE）时自动置 / 清 `FLAG_KEEP_SCREEN_ON`。gesture 族内部互转不触发。

---

### 五、快速验证路径

| # | 前置 | 操作 | 预期 |
|---|---|---|---|
| 1 | 手势开关 ON，双熄 | 解锁 | OFF → **GESTURE_MODE**，显示 "GESTURE" |
| 2 | GESTURE_MODE | 双击背屏 | → **SERVICE_ONLY**，显示时钟 |
| 3 | SERVICE_ONLY | 双击背屏 | → **GESTURE_MODE**（euP=true）|
| 4 | GESTURE_MODE | 插充电器 | → **OVERLAY_ON_GESTURE**，动画叠在 "GESTURE" 上 |
| 5 | OVERLAY_ON_GESTURE | 等 4s | → **GESTURE_MODE**，动画消失 |
| 6 | GESTURE_MODE | 电源键 | → **OFF**（powerSleep flag → hDO-）|
| 7 | OFF | 拔掉手势开关再打开 | 开关 OFF：无动作；开关 ON + 解锁：→ **GESTURE_MODE** |
| 8 | 手势开关 ON，OVERLAY_ONLY | 关开关 | → **OVERLAY_ONLY 保持**（gL-，overlay 继续）|

