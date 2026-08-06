# RearSurface v10.2 — L1 修复 + 扫描器事件化 + 状态机定型

> 日期：2026-08-06
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 (SDK 36) / HyperOS 3.0.315.0，KernelSU + LSPosed
> 前置基础见 `read_for_agnet/develop_v10_1.md`（第 7 态 BUSINESS_SERVICE + QR 捕获链路 + 开发暂停存档）
> 状态：功能链路已稳定。**状态机自本版本起定型，承担整个系统的稳定性裁决，非必要的功能新增尽量不再改动。** 本文为只写模式记录，以当前代码为准。

---

## 〇、本版本工作总览

| 项 | 内容 |
|---|---|
| L1 修复 | v10.1 遗留 Bug1（BUSINESS_SERVICE 恢复前态失败）；flag 收敛；计时器统一清理 |
| 方案 A | 扫描器结果升格为状态机输入（BusinessStart/BusinessEnd 事件）；解锁门控；占用态 ServiceRequest 语义定案 |
| 清理 | 移除早期遗留的快捷亮屏/息屏按钮 |
| 可观测性 | 状态机统一状态迁移日志（`STATE <from> -> <to> | <cause>`，TAG `RDSM`） |
| 真机验证 | 方案 A 测试 1-5 全部通过且符合预期 |

---

## 一、L1 修复（v10.1 遗留）

### 1.1 Bug1：BUSINESS_SERVICE 恢复前态失败 → 黑屏

**根因**：`isUserPresent` 依赖 `ACTION_USER_PRESENT` 广播更新缓存值。广播延迟/丢失时该值停留在开机初始 `false`，导致 `exitOccupied` 的恢复门控恒假，业务退出落到黑屏而非恢复前态。

**修复**：状态机构造器注入 `keyguardProvider: () -> Boolean`（`!keyguardManager.isKeyguardLocked()`），`isUserPresent` 改为**决策时现查**，不再信任广播缓存。`UserPresent`/`UserAway` 广播降级为纯触发信号。实测 Bug1 场景恢复正常。

### 1.2 散布尔收敛：`sleepIntent` 枚举

`pendingScreenOff` / `skipSleep` 两个散布尔合并为 `SleepIntent { NONE, OWNED, PROCESSING }`：

| 值 | 语义 |
|---|---|
| NONE | 无待定息屏意图 |
| OWNED | 我们发送了 SLEEP 广播，下一个 display-off 回调属于我们自己 |
| PROCESSING | 在 `handleDisplayOff` 处理期间，抑制任何嵌套息屏发送 |

### 1.3 计时器统一清理：`finalizeStateChange`

所有状态变更路径统一经过 `finalizeStateChange(old)`（applyKeepAwake → sweepTimers → notifyState），`sweepTimers()` 按新态清除不再适用的 overlay/service 定时器。从此任何转移都不会遗留过期定时器。

### 1.4 双击协调上收（qrPresent 消灭）

原 App 侧 `qrPresent` 标志与双击接收器的协调逻辑已在前一轮移除，本轮彻底完成：会话在场语义由状态机 `sessionPage` 上下文承载（见方案 A）。

---

## 二、方案 A：扫描器结果升格为状态机输入

### 2.1 背景：v10.1 实测暴露的两个体验问题

1. **解锁后不进付款码**：QR 出示期间电源键锁屏双熄，再解锁后停留在最近黑屏态，不回付款码。
2. **锁屏后双击被劫持**：锁屏双熄后双击背屏显示付款码，而预期是"主屏熄灭 → 背屏被独立使用 → 显示桌面时钟"。

### 2.2 根因（代码级）

- 锁屏时 `SystemServiceHook.syncScanner()` 只停扫，**不重置 `tracking`、不发 QR_STOP**。
- 解锁后重新扫描首帧：`first = !tracking` = false → 发的是 **QR_FRAME** 而非 QR_START；App 的 `qrReceiver` 对 QR_FRAME 只刷新图片不占用 → 背屏永不回付款码（问题 1）。
- 会话残留期间，双击被状态机前置规则无条件劫持（无解锁门控）→ 锁屏双击显示付款码（问题 2）。

### 2.3 修复

**扫描器（`SystemServiceHook.java`）**——锁屏停扫时：
```java
if (tracking) {
    tracking = false;
    qrMissCount = 0;
    sendQrBroadcast(ACTION_QR_STOP);   // 锁屏即结束会话
}
```
解锁后 tracking 已重置 → 主屏仍在付款码则首帧必发 QR_START → App 重新占用。

**状态机（`RearDisplayStateMachine.kt`）**——新增两个事件：
```kotlin
data class BusinessStart(val page: ServicePage) : Event()  // 外部业务会话开始
data object BusinessEnd : Event()                          // 外部业务会话结束
```
`transition()` 前置处理（在任何状态匹配之前）：
- `BusinessStart(page)`：`sessionPage = page`；已占用 → 替换页；否则 `occupyPage(page)`。
- `BusinessEnd`：`sessionPage = null`；已占用 → `exitOccupied(restore = true)`。

**双击劫持加解锁门控**（App 侧双保险）：
```kotlin
if (event is UserDoubleClick && sessionPage != null
    && keyguardProvider() && currentState != State.BUSINESS_SERVICE) {
    occupyPage(sessionPage!!); return
}
```
锁屏（主屏熄灭）双击一律走正常语义 → 显示桌面时钟，绝不被业务模态劫持。

**App（`SubScreenService.java`）**：`qrReceiver` 退化为纯 relay——QR_START → `transition(BusinessStart(qrCodePage))`；QR_FRAME → `qrCodePage.updateQrImage(bmp)`（**直通，不进状态机**，避免 1fps 事件洪泛）；QR_STOP → `transition(BusinessEnd)`。

### 2.4 设计原则（用户定案）

**辅助支付资格 = 主屏解锁 ∧ 主屏当前显示付款码**：
- 主屏亮且在付款码 → 无论背屏亮灭，都处于辅助支付态（双击 = 开/关镜像；解锁后自动跟随）。
- 主屏灭（锁屏） → 背屏被独立使用（双击 → 桌面时钟）。

### 2.5 真机验证（1-5 全部通过）

| # | 场景 | 预期 | 结果 |
|---|---|---|---|
| 1 | 解锁 + 打开付款码 | 背屏自动进付款码镜像 | ✅ |
| 2 | 双击背屏 → 黑屏 → 再双击 | 开/关镜像（回付款码）| ✅ |
| 3 | 电源键锁屏双熄 → 双击背屏 | 显示时钟而非付款码 | ✅ |
| 4 | 解锁且主屏仍在付款码 | 背屏自动回付款码 | ✅ |
| 5 | 解锁且主屏已不在付款码 | 背屏保持黑屏/时钟，双击不回付款码 | ✅ |

---

## 三、清理：移除快捷亮屏/息屏按钮

早期为测试背屏唤/息屏权限而留的遗留 UI，现已无实际用途，随本版本移除：

- `ConfigScreen.kt`：删除快捷按钮 item。
- `SubScreenService.java`：删除静态 `requestServiceOn()`（无参）与 `requestServiceOff()`；**保留**带参 `requestServiceOn(ServicePage)`（LaunchPage 依赖）。
- `strings.xml`：删除 `config_to_sleep` / `config_wake_up`。

---

## 四、可观测性：统一状态迁移日志

所有状态变更统一经 `finalizeStateChange(old)`，输出统一格式（`Log.d`，TAG = `RDSM`）：

```
RDSM: STATE <from> -> <to> | <cause>
```

`cause` 由 `lastTrigger` 承载，在四个入口设置：`transition`（事件名，带页 id）、`handleDisplayOff`（`displayOff:forceOff` / `displayOff:timeout`）、`setGestureEnabled`（`gestureEnabled=on/off`）、`requestServiceOff`（`ServiceOff`）。原 `→ $currentState` 行已删除，`event=... from ...` 详情行保留。

抓取：`adb logcat -s RDSM` 或 `adb logcat | grep "STATE "`。

---

## 五、★ 状态机当前逻辑与状态完整声明（权威参考）

> 本节是状态机定型后的唯一权威说明，改状态机前必须先读本节并确认改动不违反"定型"约束（见第七节）。

### 5.1 构造与输入

```kotlin
class RearDisplayStateMachine(
    ctx: Context,                         // 发广播（WAKE/SLEEP/STATE_SYNC/POWER_SLEEP_CONSUMED）
    host: HostPresentation,               // 页面/手势层/keep-awake 的门面
    homePageSupplier: (Display) -> ServicePage,   // 默认首页工厂（DesktopPage）
    keyguardProvider: () -> Boolean       // 决策时现查"用户在场"（!isKeyguardLocked()）
)
```

### 5.2 七种状态

```
OFF                 — 背屏熄（断电），无内容
OVERLAY_ONLY        — 仅叠加通知（如充电动画）
SERVICE_ONLY        — 服务页全屏（如点阵时钟）
OVERLAY_ON_SERVICE  — 服务页 + 叠加通知
GESTURE_MODE        — 黑屏保电，手势服务激活（视觉 = OFF）
OVERLAY_ON_GESTURE  — 手势层 + 叠加通知
BUSINESS_SERVICE    — 业务占用态（模态）：吞 overlay、快照前态、退出恢复
```

### 5.3 事件

```
UserDoubleClick     — 用户双击背屏（hook relay）
OverlayRequest(page, durationMs=4000) — 请求叠加通知（插电/通知）
OverlayFinished     — 通知动画结束（状态机内部定时器）
ServiceTimeout      — 占位，永不实际发出（服务页超时由 OS 实现，经 handleDisplayOff 归拢）
UserPresent         — 用户解锁（触发信号，真值现查）
UserAway            — 用户离开（触发信号，真值现查）
ServiceRequest(page?) — 业务请求显示服务页（requestServiceOn）
ServiceOff          — 业务请求收束黑屏
BusinessStart(page) — 外部业务会话开始（扫描器驱动，QR_START）
BusinessEnd         — 外部业务会话结束（扫描器驱动，QR_STOP）
```

### 5.4 隐藏上下文（转移行为的第二维，勿忽略）

| 上下文 | 类型 | 说明 |
|---|---|---|
| `sessionPage` | ServicePage? | 业务会话在场（sess）。非空时双击被劫持为业务开关 |
| `gestureEnabled` | Boolean | 手势开关（用户偏好） |
| `isUserPresent` | 现查 | `keyguardProvider()`；`euP = gestureEnabled ∧ isUserPresent` |
| `sleepIntent` | SleepIntent | NONE / OWNED / PROCESSING（见 1.2） |
| `priorStack` | PriorStack? | BUSINESS_SERVICE 占用前快照 (state, page) |
| `lastTrigger` | String? | 仅日志用 |

### 5.5 transition() 前置规则（先于状态匹配）

1. **双击劫持**：`UserDoubleClick ∧ sess ∧ 用户在场 ∧ 当前≠BUSINESS_SERVICE` → `occupyPage(sessionPage)`（业务模态优先）。
2. **BusinessStart**：`sessionPage = page`；已占用 → 替换页；否则 `occupyPage(page)`。
3. **BusinessEnd**：`sessionPage = null`；已占用 → `exitOccupied(restore=true)`。

### 5.6 完整转移表

符号：`euP` = gestureEnabled ∧ 用户在场；`(sess 时被劫持)` 表示该行在会话在场时被前置规则 1 覆盖。

#### OFF
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| UserDoubleClick | (sess 时被劫持) | screenOn + showService(home) | SERVICE_ONLY |
| ServiceRequest | | screenOn + showService(page∨home) | SERVICE_ONLY |
| OverlayRequest | euP | screenOn + showGestureLayer + showOverlay | OVERLAY_ON_GESTURE |
| OverlayRequest | ¬euP | screenOn + showOverlay | OVERLAY_ONLY |
| UserPresent | gestureEnabled | screenOn + showGestureLayer | GESTURE_MODE |
| 其余（ServiceOff/UserAway/OverlayFinished/ServiceTimeout/UserPresent∧¬gestureEnabled） | | 无 | OFF（不变） |

#### OVERLAY_ONLY
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| OverlayFinished | euP | dismissOverlay + showGestureLayer | GESTURE_MODE |
| OverlayFinished | ¬euP | dismissOverlay + screenOff | OFF |
| ServiceRequest | | showService(page∨home) | OVERLAY_ON_SERVICE |
| ServiceOff | euP | dismissOverlay + showGestureLayer | GESTURE_MODE |
| ServiceOff | ¬euP | dismissOverlay + screenOff | OFF |
| UserDoubleClick | (sess 时被劫持) | showService(home) | OVERLAY_ON_SERVICE |
| UserPresent | gestureEnabled | showGestureLayer | OVERLAY_ON_GESTURE |
| UserAway | | dismissOverlay + screenOff | OFF |
| 其余 | | 无 | 不变 |

#### SERVICE_ONLY
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| OverlayRequest | | showOverlay | OVERLAY_ON_SERVICE |
| ServiceRequest | 带参 | showService(page) | SERVICE_ONLY（不变，换页） |
| ServiceRequest | 无参 | 无 | 不变 |
| ServiceOff / UserDoubleClick / ServiceTimeout | euP | dismissService + showGestureLayer | GESTURE_MODE |
| ServiceOff / UserDoubleClick / ServiceTimeout | ¬euP | dismissService + screenOff | OFF |
| UserPresent / UserAway | | 无 | 不变 |

#### OVERLAY_ON_SERVICE
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| OverlayFinished | | dismissOverlay | SERVICE_ONLY |
| ServiceRequest | 带参 | showService(page) | 不变（换页） |
| ServiceRequest | 无参 | 无 | 不变 |
| ServiceOff / UserDoubleClick / ServiceTimeout | euP | dismissOverlay + dismissService + showGestureLayer | GESTURE_MODE |
| ServiceOff / UserDoubleClick / ServiceTimeout | ¬euP | dismissOverlay + dismissService + screenOff | OFF |
| 其余（OverlayRequest/UserPresent/UserAway） | | 无 | 不变 |

#### GESTURE_MODE
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| UserDoubleClick | (sess 时被劫持) | dismissGestureLayer + showService(home) | SERVICE_ONLY |
| ServiceRequest | | dismissGestureLayer + showService(page∨home) | SERVICE_ONLY |
| OverlayRequest | | showOverlay | OVERLAY_ON_GESTURE |
| UserAway | | dismissGestureLayer + screenOff | OFF |
| 其余（ServiceOff/UserPresent/OverlayFinished/ServiceTimeout） | | 无 | 不变 |

#### OVERLAY_ON_GESTURE
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| OverlayFinished | | dismissOverlay | GESTURE_MODE |
| ServiceRequest | | dismissGestureLayer + showService(page∨home) | OVERLAY_ON_SERVICE |
| ServiceOff | | dismissOverlay | GESTURE_MODE |
| UserDoubleClick | (sess 时被劫持) | dismissGestureLayer + showService(home) | OVERLAY_ON_SERVICE |
| UserAway | | dismissOverlay + dismissGestureLayer + screenOff | OFF |
| 其余 | | 无 | 不变 |

#### BUSINESS_SERVICE（模态态）
| 事件 | 条件 | 动作 | 目标 |
|---|---|---|---|
| OverlayRequest | | 静默吞 | 不变 |
| ServiceRequest | 带参 | showService(page)（替换占用页） | 不变 |
| ServiceRequest | 无参 | 无（占用优先） | 不变 |
| UserDoubleClick | | exitOccupied(restore=false) | euP ? GESTURE_MODE : OFF |
| ServiceOff | | exitOccupied(restore=true) | 按 priorStack 恢复 |
| 其余 | | 无 | 不变 |

### 5.7 独立路径（不经过 transition 的状态变更）

**`setGestureEnabled(on)`**：ON 且 (OFF∧用户在场)→GESTURE_MODE；ON 且 (OVERLAY_ONLY∧用户在场)→OVERLAY_ON_GESTURE；OFF 且 GESTURE_MODE→OFF；OFF 且 OVERLAY_ON_GESTURE→OVERLAY_ONLY；其余仅改 flag。均经 `finalizeStateChange`。

**`requestServiceOn(page)`** → `transition(ServiceRequest(page))`；**`requestServiceOccupy(page)`** → `transition(BusinessStart(page))`。

**`requestServiceOff()`**：已占用 → `exitOccupied(restore=true)`；否则 → `transition(ServiceOff)`。

**`handleDisplayOff()`**（系统主动熄屏；OWNED 先消费返回）：
- `forceOff = powerSleep ∨ ¬euP`：
  - forceOff=true（电源键 / 用户离开）→ `dismissAllContent` → OFF
  - forceOff=false（超时，用户仍在）→ `screenOn` + 按态迁移：
    - GESTURE_MODE / OVERLAY_ON_GESTURE / OFF → 保持
    - OVERLAY_ONLY → showGestureLayer → OVERLAY_ON_GESTURE
    - SERVICE_ONLY → dismissService + showGestureLayer → GESTURE_MODE
    - OVERLAY_ON_SERVICE → dismissOverlay + dismissService + showGestureLayer → GESTURE_MODE
    - BUSINESS_SERVICE → exitOccupied(restore=false)

**`occupyPage(page)`**：快照 `priorStack=(state, currentPage)` → dismissAllContent → screenOn → showService → BUSINESS_SERVICE → finalizeStateChange → `onOccupyChanged(true)`。

**`exitOccupied(restore)`**：先 `clearOccupyResources()`（dismissService + priorStack=null + `onOccupyChanged(false)`）：
- `restore ∧ priorStack≠null ∧ 用户在场`：
  - 前态 OFF → screenOff → OFF
  - 前态 ∈ {GESTURE_MODE, OVERLAY_ON_GESTURE, OVERLAY_ONLY} → gestureEnabled ? GESTURE_MODE : OFF
  - 前态 ∈ {SERVICE_ONLY, OVERLAY_ON_SERVICE} → showService(stack.page) → SERVICE_ONLY
  - 其余 → OFF
- 否则 → euP ? GESTURE_MODE : OFF

### 5.8 动作副作用（测试/排查断言目标）

| 动作 | 副作用 |
|---|---|
| screenOn / screenOff | 广播 WAKE / SLEEP + sleepIntent 置 NONE / OWNED |
| showService / dismissService | host.createAndShowServicePage / removeServicePage |
| showOverlay / dismissOverlay | host.showOverlayPage / dismissOverlayPage + overlay 定时器管理 |
| showGestureLayer / dismissGestureLayer | host 对应方法（纯黑层） |
| finalizeStateChange | applyKeepAwake + sweepTimers + `STATE` 日志 + 广播 STATE_SYNC(state) |
| exitOccupied / occupyPage | `onOccupyChanged(false/true)`（App 亮度副作用钩子）|

### 5.9 keep-awake 随态

`keepAwakeStates = { GESTURE_MODE, OVERLAY_ON_GESTURE, BUSINESS_SERVICE }`，进出时自动置/清 `FLAG_KEEP_SCREEN_ON`；与用户手动 keep-awake 设置（`HostPresentation.userKeepAwake`）按 OR 合并，互不覆盖。

---

## 六、广播协议（当前全集）

| Action（`top.mlyr.rearsurface.*`） | 方向 | 用途 |
|---|---|---|
| EVENT_USER_DOUBLE_CLICK | Hook → App | 双击 relay（带 FLAG_RECEIVER_FOREGROUND）|
| WAKE / SLEEP | App → Hook | 背屏电源控制（reason=5，不拦截）|
| BRIGHTNESS / AUTO_BRIGHTNESS / GET_BRIGHTNESS | App → Hook | 亮度控制（Binder transact）|
| CURRENT_BRIGHTNESS | Hook → App | 亮度回读（fallback 广播）|
| STATE_SYNC | App → Hook | 状态机状态同步（cachedState）|
| POWER_SLEEP_CONSUMED | App → Hook | 通知 Hook 清 `rearsurface_power_sleep` |
| COVER_BLOCK | App → Hook | 背屏保护开关 |
| GESTURE_CAPTURE / GESTURE_CONFIG | App → Hook | 手势开关 / 参数 |
| REGISTER_KEEPER / KEEPER_LINKED / REQUEST_KEEPER | 双向 | Binder 死亡回调保活握手 |
| QR_START / QR_FRAME / QR_STOP | Hook → App | 业务会话生命周期 + 图片帧 |

---

## 七、★ 稳定性契约（重要）

状态机（`RearDisplayStateMachine.kt`）自本版本起**定型**，是整个系统的唯一状态裁决中心，已承担全部背屏电源、页面生命周期、模态管理、手势门控的稳定性。约束：

1. **非必要的功能新增尽量不触碰状态机**：新业务优先走现有事件/路径接入（如 BusinessStart/BusinessEnd 已是通用会话事件），不新增状态、不新增协调布尔。
2. 确需改动时，必须同步更新本文 5.6 转移表与 `state_transition_test_matrix` 类文档，并跑通本节验证协议。
3. 状态机的"定型"边界 = 第七态模型 + 前置规则 + 隐藏上下文。任何把"会话/模态"塞回 App 侧布尔的做法均属倒退，禁止。
4. 页面级副作用（图片刷新、亮度 boost）留在 App / HostPresentation 侧，经 `onOccupyChanged` 回调与直通 API（如 `updateQrImage`）驱动，不得回流状态机。

---

*本文档由 v10.2 会话整理。核心产出：L1 四项修复（Bug1 现查 Keyguard、sleepIntent 收敛、计时器统一清理、双击协调上收）、方案 A（扫描器事件化 + 解锁门控 + 占用态 ServiceRequest 语义）、快捷按钮清理、统一状态日志，以及状态机当前逻辑与状态（第五节）作为定型后的唯一权威参考。*
