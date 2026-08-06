# SubDashboard v8.4 — 背屏手势服务：触摸捕获 → 注入管线打通（MVP）

> **⚠️ 状态标记（2026-08-06）**：本文"v8.4.1 追加"节所述**手势通知 / 悬浮横幅 / 快捷开关均不存在于当前代码**（v9.3.2 审计确认文档超前）；`armThreshold` 默认值代码为 `30f`（广播缺省 15f），注入器字段见 `SystemServiceHook.java#RearGestureInjector`。触控板 MVP 与 `pointerId=0` 结论仍有效。

## 概述

v8 主线目标（背屏手势服务）在 v8.1~v8.3 完成状态机（六态 + Keyguard 驱动）与 Greeze 冻结修复后回归。本版本完成三大里程碑：

1. **触摸捕获**：从 system_server 捕获背屏全量触摸事件，App 侧实时日志区可视化。
2. **注入管线打通**：确认 Xiaomi fork 的注入语义（`android.hardware.input.InputManager` / `injectInputEventToTarget` / 无 pid 自注入守卫），定位并修复触摸注入被原生调度器拒绝的根因（pointerId）。
3. **触控板模型（合成触摸重定向）**：放弃 AXIS_VSCROLL 语义，把背屏变成主屏的第二触摸面——原始坐标 1:1 重定向，不经过任何意图翻译。**真机确认 MVP**：背屏滑动可翻页桌面、开合控制菜单。

---

## 环境信息

| 项目 | 值 |
|---|---|
| 设备 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| 系统 | Android 16 (SDK 36) / HyperOS 3.0.315.0 |
| Root | KernelSU + LSPosed (minVersion 93) |
| 包名 | `top.mlyr.subscreencenter`（namespace），源码包 `top.mlyr.subscreen` |
| 背屏 / 主屏 | Display #1 904×572 / Display #0 1220×2656 |
| 主屏触控设备 | `Xiaomi_Touch_Input_0` (deviceId=3)；背屏 `Xiaomi_Touch_Input_1` (deviceId=4) |
| 编译 | `$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"; .\gradlew.bat installDebug --no-configuration-cache` |

---

## 一、阶段一：背屏手势捕获（实时触摸日志）

### 目标

在手势服务尚未实现前，先验证"从 system_server 拿到背屏全量触摸"这一数据源，并提供可视化调试手段。

### 实现

**Hook 点**（`SubscreenHook.java:524 installGestureCaptureHook`）：

```
MiuiSubscreenDoubleTapGesture.onPointerEvent(MotionEvent)  ← 背屏所有触控的统一入口
  └─ beforeHookedMethod → handleRearTouch()   （纯观察，不 setResult，不干扰双击检测）
```

- 类：`com.miui.server.input.gesture.multifingergesture.gesture.MiuiSubscreenDoubleTapGesture`
- 挂载带 10 次指数退避重试（`1000L * attempt`），防 handleLoadPackage 时类未加载
- 所有异常静默吞，不影响 system_server

**广播协议**：

| Action | 方向 | 用途 |
|---|---|---|
| `top.mlyr.subscreen.GESTURE_CAPTURE` | App → Hook | 开关捕获（`gestureCaptureEnabled`），随"背屏手势"开关联动 |
| `top.mlyr.subscreen.GESTURE_EVENT` | Hook → App | 实时触摸事件（DOWN/MOVE/UP/GESTURE 汇总），带 `FLAG_RECEIVER_FOREGROUND` |

`GESTURE_EVENT` 数据：type / x / y / time；`GESTURE` 类型附加 startX/Y、endX/Y、dur、dx/dy。

**App 侧日志区**（`MainActivity.kt`）：黑底绿字 monospace 滚动区，最多 300 条，格式：
```
HH:mm:ss.SSS DOWN (x, y)
HH:mm:ss.SSS MOVE (x, y)
HH:mm:ss.SSS GESTURE start(..)->end(..) dur=..ms d=(..)
```

### 验证

真机日志区实时刷新，完整轨迹（DOWN → ~10 MOVE → UP → 汇总）可复现。确认 `onPointerEvent` 在屏幕 ON 时全量输出 MotionEvent，与 `subscreen_touch_event.md` 结论一致。

---

## 二、阶段二：方案A（AXIS_VSCROLL 注入）尝试与否定

按 `development_idea_v8.md` 的既定方案实现"语义1 + system_server 直连"，注入 `ACTION_SCROLL + AXIS_VSCROLL`。**真机验证被否**（详见下文根因），但此阶段产出了三个对后续至关重要的逆向发现。

### 关键逆向发现

**发现 1：`injectInputEventInternal` 不存在，Xiaomi fork 用的是 `injectInputEventToTarget`，且无 pid 自注入守卫**

AOSP 的 `injectInputEventInternal(InputEvent, pid, uid, mode)` 在此 ROM 不存在（`findAndHookMethod` 以 `#exact` 报错，8 次重试全部失败）。反编译 `services.jar` 确认实际链路：

```java
public boolean injectInputEvent(InputEvent event, int mode) {
    return injectInputEventToTarget(event, mode, -1);
}
// 无 pid == Process.myPid() 守卫！
// 仅校验 checkCallingPermission(INJECT_EVENTS)（system uid 1000 天然持有）
// InputManagerServiceStubImpl.rejectInputInjection() 仅 UAT 场景(PRESERVE_CRIME_SCENE)拦截，默认 false
```

**结论：system_server 自身注入不被 Java 层拒绝。**

**发现 2：`android.view.InputManager` 客户端类已不存在 → `android.hardware.input.InputManager`**

注入时 `Class.forName("android.view.InputManager")` / `XposedHelpers.findClass(..., sysCl)` 均抛 `ClassNotFoundException: android$view$InputManager`。反编译 framework 确认：**Android 12+ 重构后客户端类迁移为 `android.hardware.input.InputManager`**（`getInstance()` + `injectInputEvent(InputEvent, int)` → `InputManagerGlobal` → Binder）。这也修正了 `development_idea_v8.md` 中基于旧 API 的假设。

**发现 3：AXIS_VSCROLL 语义缺陷（scroll factor 放大）**

`AXIS_VSCROLL` 是"滚轮单位"语义，视图内部有自己的放大系数，**从 system_server 无法获知也无法校准**：

| 视图 | 每 1 单位 AXIS_VSCROLL 的实际滚动 |
|---|---|
| NestedScrollView / ScrollView | `delta × getVerticalScrollFactor()` ≈ 64px/单位（`Settings.System.scroll_factor` 默认 64） |
| Compose `verticalScroll` | 可能 1px/单位 |

`sensitivity=0.5` 时：背屏 1px → 主屏滚 32px（32 倍放大）。轻滑即触顶/触底，边界 overscroll 反弹放大 → 反复触顶触底 = "抽搐"。**即便把 UI 灵敏度下限降到 0.005 也无法跨视图一致**，因为 Compose / NestedScrollView / RecyclerView 的系数各不相同。

### 否定结论

AXIS_VSCROLL 是"高层指令"模型（告诉视图滚 X 单位，由它自行放大），无法实现目标模型——**实时、位置锁定（手指↔内容 1:1）、可回滚、动作重定向**。这是语义层的结构性限制，非调参可解决。

---

## 三、阶段三：触控板方案（合成触摸重定向）

### 设计

把背屏当成主屏的**触控板**：主屏固定锚点，背屏手指位移 × 增益 → 锚点指针位移，注入真实 `DOWN→MOVE→UP` 触摸流。**不经过任何意图翻译**——主屏 App 原生解释这个拖拽（滚动、翻页、fling、overscroll 全部由视图处理）。

```
背屏手指 (x, y) ──► 锚点(610, 1062) + 位移×gain ──► 注入 SOURCE_TOUCHSCREEN 触摸流到 Display #0
                     锚点下即主屏内容区，(0.5, 0.4) 归一化，可配置
```

**核心模块**（`SubscreenHook.java:923 RearGestureInjector`）：

- **ARM 阈值**（`armThresholdPx=15`）：DOWN 后累计位移越过阈值才注入 DOWN——纯点按不转发、不误触主屏锚点。
- **非阻塞契约**：InputReader 管线（`onPointerEvent` 调用线程）**只做浮点运算 + post**；注入动作全部投递到独立 `HandlerThread("RearInjection")`（`ensureInjectHandler`，`SubscreenHook.java:678`）。
- **节流**：MOVE 注入按 `injectIntervalMs=16ms`（60Hz）节流，节流期间保持最新位置——视图仍拿到完整位移，绝不以高频率淹没调度器。
- **反射缓存**：`InputManager` 类/方法、`injectInputEventToTarget` 方法首次解析后缓存（`cachedImClass` 等），热路径零反射。
- **锚点**：主屏 `(anchorXFrac, anchorYFrac)=(0.5, 0.4)`，`computeAnchorPx()` 每次手势开始时经 `getRealSize` 刷新主屏尺寸。
- **复位安全**：门控失活（`gestureActive()` 翻转）时 `reset()` 必释放 UP，杜绝主屏"卡住的指针"。

**门控**（`SubscreenHook.java:647 gestureActive`）：

```
gestureCaptureEnabled（背屏手势开关）∧ cachedState ∈ {GESTURE_MODE, OVERLAY_ON_GESTURE}
```

`cachedState` 由 App 状态机经 `STATE_SYNC` 广播同步；门控翻转瞬间 `reset()` 注入器。

### 调试历程（触摸注入被原生调度器拒绝 → 定位根因）

注入管线打通后，触摸注入（`SOURCE_TOUCHSCREEN`）**全部 `injectInputEvent ret=false`**（`InputManagerService: Input event injection from pid ... failed`），而此前的 `ACTION_SCROLL` 返回 true。逐项排除：

| 变量 | 测试值 | 结果 | 结论 |
|---|---|---|---|
| displayId | 反射 `setDisplayId(0)` 后回读 `getDisplayId()` = **0** | 正确 | ✗ 非问题 |
| deviceId | 0（虚拟）→ 3（真实主屏触控 `Xiaomi_Touch_Input_0`） | 均失败 | ✗ 非问题 |
| 注入模式 | ASYNC(0) → WAIT_FOR_FINISH(2) | 均失败 | ✗ 非问题 |
| 注入者 pid | probe hook 读 `Binder.getCallingPid()` = myPid(3853)，**与 shell 不同但仍失败** | — | 证明 pid 非问题（shell 注入成功） |
| **pointerId** | **250 → 0** | **失败 → 成功** | ✓ **根因** |

**根因：pointerId=250 被原生 InputDispatcher 拒绝**（`INPUT_EVENT_INJECTION_FAILED`）。改成 0（与 shell `input` 工具一致）后 `injectInputEvent ret=true`。

shell 对照实验（`adb shell input swipe`）：注入成功、无 failed 日志、probe hook 可见其 `ACTION_MOVE`——证明**注入路径本身有效，差异在事件内容**。

### MVP 确认

真机验证：主屏在桌面时，背屏下滑可打开主屏控制菜单、上滑关闭；左右滑动可翻页桌面。**背屏成为主屏的实时第二触摸面**。

### 翻转开关

新增 `invertX` / `invertY`（`GESTURE_CONFIG` 广播热更新，App UI 开关持久化），`onMove/onUp` 中 `dx/dy` 乘 ±1，实现左右/上下映射方向反转。

---

## 四、运行时配置（GESTURE_CONFIG 广播）

| 参数 | 默认 | 说明 |
|---|---|---|
| `gain` | 1.0 | 位移映射增益（App 滑块 0.5~3.0） |
| `invertX` / `invertY` | false | 左右 / 上下映射翻转 |
| `armThreshold` | 15px | 触发拖拽的累计位移阈值（防点按误触） |
| `injectInterval` | 16ms | MOVE 注入节流间隔 |
| `anchorX` / `anchorY` | 0.5 / 0.4 | 锚点归一化坐标 |
| `deviceId` | 0 | 合成触摸设备 id（复刻 shell） |
| `injectMode` | 2 | 注入模式（2=WAIT_FOR_FINISH 当前可用；0=ASYNC 待验） |

全部 volatile 字段、主线程写入、注入线程读取，免重启调参。

---

## 五、已知问题

### 1. 不丝滑（时好时坏）

当前 `injectMode=2`（WAIT_FOR_FINISH），每次注入阻塞注入线程直到事件被调度。输入线程不阻塞（仅 post），但高负载下注入队列可能积压 → 跟手延迟。**待验证：`injectMode=0`（ASYNC）在 pointerId=0 修复后是否可用**，若能则更符合非阻塞目标。

### 2. 多次点按后失效，需等待恢复

背屏多次点按会被系统 `MiuiSubscreenDoubleTapGesture` 识别为双击 → 触发 `goToSleepWithDisplayId(reason=6)` → hook relay `UserDoubleClick` → 状态机在 `GESTURE_MODE ↔ SERVICE_ONLY` 间切换 → 若落在 SERVICE_ONLY（时钟页），手势门控关闭，滑动无效果。恢复 = 主屏熄屏再点亮（UserAway→OFF→UserPresent→GESTURE_MODE）或再次双击。

### 3. 实时性（Low Latency）与意图判定（Intent Disambiguation）的固有矛盾

触控板实时重定向把"点按"也转发为主屏 click；但触控映射实际只需要滑动。过滤的本质是"延迟决策"（arm 阈值，有起步死区）或"事后撤销"（DOWN 立即转发 + UP 时判 tap 注入 CANCEL，有按压闪烁），两者都无法同时做到零延迟且零副作用——这是架构层的不可调和矛盾。双击检测（InputReader 层，独立于转发）进一步使"双击意图在 400ms/100ms 窗口内不可预知"。当前以 ARM 阈值（纯点按不转发）为折中，未做 UP 时 CANCEL 兜底。

---

## 六、变更文件清单

| 文件 | 变更 |
|---|---|
| `app/src/main/java/top/mlyr/subscreen/SubscreenHook.java` | 手势捕获 hook、RearGestureInjector（触控板）、非阻塞注入线程、反射缓存、`GESTURE_CAPTURE`/`GESTURE_CONFIG`/`GESTURE_EVENT` 广播、注入探针 hook |
| `app/src/main/java/top/mlyr/subscreen/SubScreenService.java` | `sendGestureCaptureBroadcast()`、onStartCommand 手势联动（含 3s 延迟重发兜底） |
| `app/src/main/java/top/mlyr/subscreen/MainActivity.kt` | 实时触摸日志区、背屏手势参数区（映射增益/左右翻转/上下翻转）、`sendGestureConfig()` |

---

## 七、后续方向

1. **注入模式 A/B**：`injectMode=0`（ASYNC）验证，改善"不丝滑"。
2. **点击过滤兜底**：UP 时若总位移 < 拖拽确认阈值 → 注入 CANCEL 而非 UP（消除 sloppy tap 转发）。
3. **双击冲突**：手势模式下禁用系统双击（`setBackscreenDoubleTapEnable(false)`）+ App 面板提供退出；或 relay 时序过滤。
4. **多指重定向**：主屏原生支持多点触控，可扩展为多指重定向（pinch 等），但需先解决单指稳定性与"卡住指针"风险。
5. **锚点 UI 化**：暴露锚点坐标配置，规避个别 App 误触区。

---

## 附：本次会话沉淀的关键知识

- **Android 12+ 移除 `android.view.InputManager`**，客户端类迁移至 `android.hardware.input.InputManager`；`MotionEvent` 旧版 `obtain(long,...,int[],float[],...)` 重载在 SDK 36 亦被移除。
- **Xiaomi fork 的 `InputManagerService.injectInputEvent` 无 `injectInputEventInternal`，改用 `injectInputEventToTarget(InputEvent, mode, targetUid, ...)`，且无 pid==myPid 自注入守卫**（对照 AOSP）。
- **合成触摸注入的 `pointerId` 必须是合法值（0）**，越界 id（250）被原生 InputDispatcher 以 `INPUT_EVENT_INJECTION_FAILED` 拒绝。
- **AXIS_VSCROLL 是"滚轮单位"语义，视图内 scroll factor 放大（NestedScrollView ≈64px/单位），无法实现 1:1 位置锁定映射**——这是选择触控板方案（合成触摸）的直接原因。
- 注入链路最终形态：`handleRearTouch` → `RearGestureInjector` → `postInject`(HandlerThread) → `injectTouch` → `injectViaHardwareInputManager`(反射 `android.hardware.input.InputManager`) / `injectViaImsInstance`(反射 `injectInputEventToTarget`)。

---

# v8.4.1 手势点击/滑动冲突治理 + 手势状态通知

> 日期：2026-08-04。本文档末尾追加本节，记录"点击 vs 滑动"冲突的最终落地方案与手势状态通知优化。均为 App 层 + `RearGestureInjector` 变更，`SubscreenHook.java` 改动需重启手机，其余仅 force-stop + start。

## 一、背景：本质冲突

背屏手势态需同时满足两个相互矛盾的需求：

1. **双击切换**（既定设计）：背屏双击 → 系统 `MiuiSubscreenDoubleTapGesture` 检测 → `goToSleepWithDisplayId(1, reason=6)` → Hook relay `UserDoubleClick` → 状态机切换工作状态。该管线与触摸转发完全独立、互不干扰。
2. **触摸转发**（触控板模型）：原始触摸应完整转发，但设计上**只需转发位移明显的滑动**，点击/长按/双击应被本地吞掉、不污染主屏。

**结论**：不能用时间等待（400ms 双击窗口）做意图判断——会形成明显的滑动感知延迟；改用**物理位移（Touch Slop）迟滞策略**，这也是 Android 原生判定"点击 vs 滑动"的成熟机制。

## 二、Touch Slop 两档转发策略（已实现）

### Tier-1：ARM（区分"是否滑动"）

- `armThresholdPx` 默认 **15 → 30**（`GESTURE_CONFIG` 可热调）。
- `onDown` 只在本地记录 `rearStartX/Y` 与锚点；`onMove` 累计位移，`|Δ| < armThresholdPx` 期间**绝不转发**（点击/双击/长按本地吞掉）；越过阈值即 `engaged=true` 并注入 DOWN（位于 `anchor + 累计位移×gain`，映射连续无跳变）。

### Tier-2：SUPPRESS（UP 时抑制误点击）

- 新增 `suppressThresholdPx`（默认 **0 = 自动**，`GESTURE_CONFIG` 可覆盖）。
- 新增 `synthDownX/Y`：注入 DOWN 时记录基准位置。
- `onUp`：`dragPx = hypot(synth − synthDown)`（应用实际看到的拖拽量，含 gain、post-engagement）与阈值比较：
  - `dragPx < 阈值` → 注入 **ACTION_CANCEL** 而非 UP，令主屏那次"点击"失效（视图收到 DOWN + 小位移 + CANCEL 不触发 click）；
  - 否则注入 **ACTION_UP**，保留 fling 惯性（CANCEL 会砍掉滚动动量）。
- `mainScreenSlopPx()`：`ViewConfiguration.get(serviceCtx).getScaledTouchSlop()` 自动取主屏有效 slop（≈8dp @ 520dpi = 26px），静态缓存。

### 为何滑动的 Down 会"碰到"锚点元素（设计澄清）

单击/双击确实被拦截，但**滑动被转发**时注入的 DOWN 落在固定锚点 (0.5,0.4)；主屏对该像素做命中测试，该处的 View 获得手势解释权。可滚动容器内的按钮会被框架 `onInterceptTouchEvent` 化解（不触发 click）；只有 Slider/ViewPager/地图等**自解释拖拽控件**会把滚动吃掉。属"固定锚点"副作用，与点击泄漏无关（可后续做"锚点 UI 化"）。

## 三、手势状态通知 + 快捷开关（已实现）

### 单一权威源

`SubScreenService.applyGestureState(on)` 统一处理：持久化 prefs(`gesture_enabled`) → 状态机 `setGestureEnabled` → hook `GESTURE_CAPTURE`（含 3s 重发兜底）→ 状态通知 → `GESTURE_STATE_CHANGED` 广播。UI 开关、通知按钮、启动恢复三条路径共用。

- `restoreGestureState()`：服务启动/keeper 拉起时静默恢复，仅手势仍开启时补发状态通知（避免每次开机弹"已关闭"）。
- `showGestureNotification(on)`：独立通道 `subdashboard_gesture`（IMPORTANCE_HIGH）：
  - **开启态**："背屏手势已开启 / 双击背屏可退出手势模式" + "关闭手势"动作；
  - **关闭态**："背屏手势已关闭" + **"开启手势"** 快捷动作（`PendingIntent.getService` → 回到 `applyGestureState` 闭环）。
- `MainActivity` 监听 `GESTURE_STATE_CHANGED`：仅当值与本地开关不同才更新 `gestureEnabled` + 记录日志（通知按钮切换时 UI 实时跟随，UI 自身切换不重复记录）。

### 悬浮通知（Heads-up）修复

`notify(固定 id)` 对已存在的 id 是**静默更新**，不触发 heads-up（状态栏只多图标、无横幅）。修复：每次状态变更用**递增新通知 id**（`GESTURE_NOTIFY_ID + ++gestureNotifySeq`）并 `cancel` 上一条 → 每次都作为全新通知发布 → 每次进入/退出手势态都弹悬浮横幅；并补 `PRIORITY_HIGH` + `CATEGORY_STATUS` + `DEFAULT_ALL` 强化悬浮信号。

> 已知限制：悬浮横幅仅在**主屏点亮且解锁**时由系统弹出；主屏熄灭/锁定时系统抑制横幅（通知仍进通知栏）。若 HyperOS 应用通知设置关闭"悬浮通知"，需手动开启。

### 其他

- 实时触控日志保留条数 300 → **128**（`MainActivity.kt`）。

## 四、变更文件清单

| 文件 | 变更 |
|---|---|
| `SubscreenHook.java` | `armThresholdPx` 15→30、`suppressThresholdPx`(Tier-2)、`synthDownX/Y`、`mainScreenSlopPx()`、`effectiveSuppressThreshold()`、`GESTURE_CONFIG` 增 `suppressThreshold` |
| `SubScreenService.java` | `applyGestureState`/`restoreGestureState`/`showGestureNotification`/`gestureTogglePendingIntent`/`sendGestureStateBroadcast`、递增通知 id、`GESTURE_STATE_CHANGED` 广播 |
| `MainActivity.kt` | `GESTURE_STATE_CHANGED` 接收器同步开关、触控日志 300→128 |

## 五、验证

- 构建安装成功（`BUILD SUCCESSFUL`），App 层改动 force-stop + start 生效；`SubscreenHook.java` 改动需重启手机。
- `dumpsys notification`：channel `subdashboard_gesture` `mImportance=4`（HIGH），通知标题正确发布，关闭态携带"开启手势"动作。
- 手势状态经 toggle 往返验证后恢复原状。
