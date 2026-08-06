# RearSurface v10.1 — 状态机第 7 态（业务占用） + 二维码捕获与展示（开发暂停存档）

> **⚠️ 状态标记（2026-08-06）**：本文所述 `qrPresent` 协调 flag 已被 v10.2 消灭（收编进状态机 `sessionPage`）；Bug 1（恢复前态失败→黑屏）已在 v10.2 通过 `keyguardProvider` 现查修复；QR 显示归一化最终形态（406px 固定码 / 80px 静区 / OFFSET_X_PX=130）见 v10.3 与 `docs/ref/REFERENCE.md`。

> 日期：2026-08-06
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 (SDK 36) / HyperOS 3.0.315.0，KernelSU + LSPosed
> 状态：**开发暂停**。功能链路（解锁扫描 → QR 识别 → 全分辨率裁剪 → 背屏展示）已基本跑通；但状态机设计出现早期失控隐患（栈≈session 语义未定型、布尔 flag 蔓延、广播依赖脆弱），暂停以重新梳理架构。
> 前置基础见 `read_for_agnet/develop_v10_capture.md`（Phase 0：焦点感知 + secure 捕获可行性验证）。
> 本文为只写模式记录，可能含与当前代码的偏差，以代码为准。

---

## 一、7 态状态机：设计、实现与现存问题

### 1.1 状态清单（当前）

```
OFF | OVERLAY_ONLY | SERVICE_ONLY | OVERLAY_ON_SERVICE
GESTURE_MODE | OVERLAY_ON_GESTURE | BUSINESS_SERVICE
```

`BUSINESS_SERVICE`（业务占用态）是本阶段新增：语义为"**出于业务需要，某 servicepage 临时完全占用背屏**"，两个固有属性：
- **静默吞 OverlayPage**（时效性通知过时不候，不补发）
- **页面栈恢复**（进入快照前态，业务结束恢复）

**keep-awake 随态固有**（占用即保活，并入 keepAwakeStates），但不挡双击/电源键息屏——双击被 hook 拦截 relay、电源键走 PMS 直通，两者最终都落到"最近黑屏态"。

### 1.2 双入口 / 双退出模型

| 入口 | 语义 | 使用者 |
|---|---|---|
| `requestServiceOn(page)` | 替换（无栈）→ SERVICE_ONLY | LaunchPage、快捷亮屏、桌面 |
| `requestServiceOccupy(page)` | 占用（有栈）→ BUSINESS_SERVICE | QRCodePage |

```
退出路径 A — 业务退出：requestServiceOff()
   currentState==BUSINESS_SERVICE → exitOccupied(restore=true)
   门控：restore && priorStack!=null && isUserPresent
   恢复目标：OFF → screenOff
             GESTURE族/OVERLAY_ONLY → gestureEnabled ? GESTURE_MODE : OFF
             SERVICE_ONLY/OVERLAY_ON_SERVICE → showService(原页实例) → SERVICE_ONLY

退出路径 B — 用户/系统息屏意图：双击 / 电源键 / handleDisplayOff(forceOff)
   → 丢弃栈（priorStack=null）→ 最近黑屏态（euP ? GESTURE_MODE : OFF）
```

`clearOccupyResources()`：dismissService + priorStack=null + onOccupyChanged(false)。

### 1.3 事件表（BUSINESS_SERVICE）

```
OverlayRequest    → no-op（静默吞）
UserDoubleClick   → exitOccupied(restore=false)   // 回黑屏
ServiceOff        → exitOccupied(restore=true)    // 业务退出（防御，正常走 requestServiceOff）
UserPresent/Away  → no-op
handleDisplayOff  → forceOff ? OFF : exitOccupied(false)→GESTURE
```

`onOccupyChanged(active, page)` 单向回调，**所有进出占用态的路径都触发**，供 App 执行页面级副作用（QR 亮度 prep/restore）。

### 1.4 已确认 Bug

**Bug 1（未修复）：恢复前态失败 → 黑屏**
- 现象：keep-awake 开 + DesktopPage 展示时，QR 占用 → 退出付款码页 → 黑屏而非恢复 DesktopPage。
- 首轮修复：`exitOccupied` 门控 `effectiveUserPresent` → `isUserPresent`（解除与手势开关耦合），**无效**。
- 推断根因：`isUserPresent` 依赖 `host.isUserPresent`，而它由广播更新（ACTION_USER_PRESENT 置 true / ACTION_SCREEN_OFF+keyguard 置 false）。若 ACTION_USER_PRESENT 未被可靠送达 App，该值停留在开机初始 false → 恢复门控恒 false → 黑屏。
- 佐证：**Bug 2（双击重占用）修复用 App 侧 `qrPresent`，不依赖 `isUserPresent`，修复成功**；Bug 1 恰好只依赖 `isUserPresent`，失败。不对称性强烈指向该字段。
- 修复方向（待定）：决策时刻**现查 Keyguard**（注入 keyguardProvider，`!isKeyguardLocked()`），不依赖广播缓存值。

**Bug 2（已修复）：QR 消失后再双击进 DesktopPage 而非重显示 QR**
- 根因：双击使占用态 → GESTURE，但 system_server 仍跟踪（QR 还在主屏），不再发 QR_START；二次双击走 GESTURE→home 语义。
- 修复：App 侧 `qrPresent`（QR_START→true / QR_STOP→false），双击接收器拦截——`qrPresent && 非 BUSINESS_SERVICE` 时 `requestServiceOccupy(qrPage)` 重新占用，否则走原 UserDoubleClick。效果：QR 在场时双击 = 开/关镜像；QR 消失后恢复 GESTURE↔home。

### 1.5 现存架构隐患（暂停开发的原因）

1. **"栈"实为单层 session**：`PriorStack` 只有一层，无嵌套/队列语义；"占用中再占用"仅替换页面、保留原栈。语义接近 session 而非栈，是否泛化为 session 生命周期（enter/resume/pause/exit）未定。
2. **布尔 flag 蔓延**（状态机设计失控的早期信号）：
   - 状态机内：`gestureEnabled`、`pendingOverlay`、`overlayTimeout`、`serviceTimeout`、`pendingScreenOff`、`skipSleep`、`priorStack`（对象）、`currentState`
   - App 侧：`launching`、`launchAutoBrightnessCaptured`、`qrPresent`、`qrBrightnessPrepped`、`keeperLinked`、`keeperResendAttempt`
   - 多个 flag 在状态机决策路径里"协调"而非由状态本身承载——这正是当初 v7"抹掉散落布尔字段、事件驱动唯一裁决"想消灭的东西，如今在新增面上复发。
3. **广播依赖脆弱**：`isUserPresent` 依赖 ACTION_USER_PRESENT/SCREEN_OFF 送达；`onOccupyChanged`/QR 广播依赖 hook 接收器注册时机（开机 2s 后）。
4. **回调链变深**：`onOccupyChanged` 回调 → App 亮度副作用，把"页面级副作用"部分移出了状态机，边界变得模糊。

**暂停决定**：v10 阶段可能再次重构状态机，待定方向：
- 把 BUSINESS_SERVICE 收敛为更明确的 **session/模态模型**（或独立占位态 + 栈化生命周期）；
- 用状态本身替代协调 flag（如把 `pendingScreenOff`/`skipSleep` 归入状态字段或明确的事件语义）；
- `isUserPresent` 改决策时现查 Keyguard；
- 考虑把 `onOccupyChanged` 之类回调收敛为状态机的统一事件出口。

---

## 二、二维码捕获与展示（已基本跑通）

### 2.1 扫描器（system_server）

- **门控**：解锁即扫（`KeyguardManager.isKeyguardLocked()`），**无包白名单**（包门控因小窗/系统窗口焦点劫持而废弃）。
- **idle 0.5fps**：half-res 全屏捕获（`ScreenCapture.captureDisplay` + `setCaptureSecureLayers(true)`）→ ZXing `Detector.detect()`（仅找 finder pattern，**不解码内容**）。
- **tracking 1fps**（发现 QR 后）：half-res 检测确认存在/刷新/漂移 + **full-res sourceCrop** 裁剪码区（half-res 坐标×2 + 8% 静区，钳位到屏）→ JPEG q90 → 广播。
- **QR_LOST**：连续 3 帧（1fps×3s）无码 → 广播 QR_STOP → 回 idle。
- 广播协议：`QR_START`（首帧）/ `QR_FRAME`（跟踪刷新）/ `QR_STOP`（丢失）。

```
[Scan] enabled (unlocked) / disabled (locked)
[Scan] pass N (track)         每 pass 一条（idle 2s / track 1s）
[Scan] QR LOCK x,y,w,h
[Scan] QR LOST
```

### 2.2 QRCodePage（`service/servicepage/QRCodePage.kt`）

- 白底 + 居中 ImageView；`updateQrImage(bmp)` 缓存最新帧（重挂载也能显示），替换时回收旧帧；`onDetach` 清引用。
- 生命周期完全由状态机 BUSINESS_SERVICE 模态控制；图片刷新绕过状态机直打实例。

### 2.3 App 接线（`SubScreenService.java`）

- `qrReceiver`：QR_START → `qrPresent=true` + decode+updateQrImage + `requestServiceOccupy(qrCodePage)`；QR_FRAME → decode+updateQrImage；QR_STOP → `qrPresent=false` + `requestServiceOff()`。
- `userDoubleClickReceiver` 拦截（Bug 2 修复）：`qrPresent && 非 BUSINESS_SERVICE` → 重新占用，否则原 UserDoubleClick。
- **亮度**（经 `onOccupyChanged` 回调，任何进出占用态路径触发）：进入关自动亮度+亮度 1.0（GET_BRIGHTNESS 异步捕获原手动值），退出恢复自动/手动原值；onDestroy 兜底恢复。
- `HostPresentation.getCurrentServicePage()`：为占用快照提供当前 service 页实例。

### 2.4 已验证 / 未验证

| 项 | 状态 |
|---|---|
| 解锁即扫、pass 日志、负载（后台进程 CPU≈0.4%） | ✅ |
| 微信/支付宝付款码 QR 识别 + 位置（half-res 坐标） | ✅ |
| full-res sourceCrop 裁剪 + JPEG 广播 + 背屏白底展示 | ✅ |
| 双击开关 QR 镜像（Bug 2） | ✅ |
| 退出付款码页恢复前态（Bug 1，isUserPresent 依赖） | ❌ 未修复 |
| 主屏锁屏 → QR_LOST → 收起 | 逻辑在，未回归确认 |
| overlay 静默吞（充电动画在 QR 期间被吞） | 逻辑在，未回归确认 |
| 1D 条码 | **放弃**（背屏只放 QR；手持扫码枪读 1D 直接递主屏，固定扫码器才需背屏 QR） |

---

## 三、已知边界与待定项

1. **isUserPresent 广播依赖** → 决策时现查 Keyguard（状态机注入 keyguardProvider）。
2. **BUSINESS_SERVICE 的 session 化**：单层 PriorStack 是否泛化为 session 生命周期。
3. **布尔 flag 收敛**：用状态/事件承载，减少协调 flag。
4. **状态机整体重构**：是否拆分为更小的领域模型（电源 / 页面 / 模态）。
5. **overlay 抑制的代价**：充电插入发生在 QR 出示期间被静默吞（`wasCharging` 已推进不重发）——已确认可接受，不补发。
6. **主屏锁屏期间背屏行为**：捕获帧变 Keyguard → QR_LOST → 收起；"冻结最后一帧再出示 N 秒"方案被否（不展示陈旧码）。
7. **每次改 `SystemServiceHook.java` 必须完全重启**；判断新旧版本看 CAP/Scan 日志格式。

---

*本文档由 v10.1 开发暂停会话整理。核心产出：BUSINESS_SERVICE 第 7 态的双入口/双退出/回调实现已落地，QR 捕获-裁剪-展示链路已跑通；同时如实记录了恢复前态失败（isUserPresent 广播依赖）与状态机布尔 flag 蔓延两项架构隐患，作为 v10 后续重构的输入。*
