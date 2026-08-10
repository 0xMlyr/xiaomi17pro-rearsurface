# RearSurface — 权威参考文档（REFERENCE）

> 更新：2026-08-08。2026-08-06 核对基于 `06fb84d` 工作树。
> 本文是**唯一权威**描述当前代码状态的文档。`read_for_agnet/` 下的历史 md 均为只写记录，可能含已废弃/被取代的内容；与本文冲突处，以本文与当前代码为准。

---

## 〇、文档约定

- **包名 / applicationId / namespace**：`top.mlyr.rearsurface`（v9.4 起）。
- 广播 Action 前缀一律 `top.mlyr.rearsurface.*`；Settings.Secure 键一律 `rearsurface_*`（官方 `sub_display_*` / `rear_*` 键除外，见 §5.2）。
- `SystemServiceHook.TARGET_PKG` 必须恒等于 applicationId。
- 跨进程字符串契约（广播 Action、Settings.Secure 键、组件全限定名）改动时必须**同一次提交内两端同步**，否则模块静默失效。
- 修改 `SystemServiceHook.java` 后必须**完全重启手机**（system_server 才加载新 dex）。

---

## 一、设备与环境基线

| 项目 | 值 |
|---|---|
| 设备 | Xiaomi 25098PN5AC（Xiaomi 17 Pro） |
| 系统 | Android 16 (SDK 36) / HyperOS 3.0.315.0 |
| Root | KernelSU |
| 框架 | LSPosed（minVersion 93） |
| 主屏 | Display #0，1220×2656 @520dpi，flags 0x4083 |
| 背屏 | **Display #1**，904×572 @450dpi，flags 0x418B（PRESENTATION\|TRUSTED\|OWN_DISPLAY_GROUP\|ROTATES_WITH_CONTENT），独立 PowerGroup groupId=1 |
| 构建 | AGP 9.3.1 / Gradle 9.5.0 / JDK 21 / Kotlin 2.3.21 / Compose BOM 2026.05.00 / compileSdk 37 / minSdk 31 / targetSdk 36 / ABI 仅 arm64-v8a / R8 全开 |

> `FLAG_REAR (0x2000)` 未设置于背屏；背屏 Home Activity 为 `com.xiaomi.subscreencenter/.SubScreenLauncher`（SECONDARY_HOME）。

---

## 二、三进程架构

```
┌─ system_server ── SystemServiceHook.java（注入 android）────────────────┐
│  权限绕过 / 电源 / 亮度 / 双击拦截 / 保活 / Greeze 豁免 / 手势注入 / QR 扫描 │
├─ com.android.settings ── SettingsHook.java（设置入口劫持）───────────────┤
├─ App 进程 ── SubScreenService + HostPresentation + MainActivity ─────────┤
│  状态机 7 态 / 双层页面 / Rive / Compose 控制面板                          │
└──────────────────────────────────────────────────────────────────────────┘
```

- LSPosed 入口（`assets/xposed_init`）：`top.mlyr.rearsurface.hook.SettingsHook`、`top.mlyr.rearsurface.hook.SystemServiceHook`。
- scope（`res/values/arrays.xml` 的 `xposed_scope`）：`android`、`com.android.settings`。
- 模块激活检测：App 进程无法触达 XposedBridge（scope 不含自身），由 Hook 写 `Settings.Secure["rearsurface_module_active"]=1`，App 读取该键判断。

---

## 三、进程间通信（广播协议全集）

所有广播均带 `Intent.FLAG_RECEIVER_FOREGROUND`（MIUI 广播队列延迟优化关键，505ms→5ms）。

### 3.1 App → system_server（Hook 内注册的 CommandReceiver）

| Action | Extra | 含义 |
|---|---|---|
| `WAKE` | — | 背屏唤醒（PMS BinderService.wakeUpWithDisplayId, reason=5, displayId=1） |
| `SLEEP` | — | 背屏息屏（goToSleepWithDisplayId, reason=5） |
| `BRIGHTNESS` | `value: float 0..1` | 设置背屏亮度（transact 16777200） |
| `AUTO_BRIGHTNESS` | `enable: bool` | 自动亮度开关（Settings.Secure + transact 16777214） |
| `GET_BRIGHTNESS` | `replyTo: Messenger`, `requestId: int` | 查询亮度；回传 msg.what=1, arg1=requestId, data["brightness"]（无 replyTo 时回广播 CURRENT_BRIGHTNESS） |
| `STATE_SYNC` | `state: String` | 状态机状态同步给 Hook 缓存 `cachedState` |
| `POWER_SLEEP_CONSUMED` | — | 请求 Hook 清除 `rearsurface_power_sleep` |
| `COVER_BLOCK` | `block: bool` | 背屏保护盖遮挡拦截开关 |
| `GESTURE_CAPTURE` | `enable: bool` | 背屏触摸捕获总开关 |
| `GESTURE_CONFIG` | 见 §7.2 | 手势注入参数运行时调优 |
| `QR_SCAN` | `enable: bool` | 二维码扫描开关 |
| `REGISTER_KEEPER` | `enable: bool`, `binder: IBinder` | 注册保活 Binder |

### 3.2 system_server → App

| Action | Extra | 含义 |
|---|---|---|
| `EVENT_USER_DOUBLE_CLICK` | — | 双击事件 relay（双击 wake/sleep 均 relay，reason=6 识别） |
| `KEEPER_LINKED` | — | 保活 Binder 已 linkToDeath 确认 |
| `REQUEST_KEEPER` | — | 请求 App 重发保活 Binder |
| `CURRENT_BRIGHTNESS` | `value: float` | 亮度查询回传（广播兜底路径） |
| `QR_START` / `QR_FRAME` | `jpeg: byte[]`, `modules: int` | 二维码镜像帧（首帧/刷新，JPEG q90） |
| `QR_STOP` | — | 二维码会话结束 |

### 3.3 App 内（SubScreenService 注册）

| 事件 | 触发 |
|---|---|
| `ACTION_BATTERY_CHANGED` | 未充电→充电上升沿 → `OverlayRequest(new Charging(pct), 4000L)` |
| `ACTION_USER_PRESENT` | → `UserPresent`（状态机决策时仍现查 Keyguard） |
| `ACTION_SCREEN_OFF` | 延迟 1s 后 `isKeyguardLocked()` → `UserAway` |
| `EVENT_USER_DOUBLE_CLICK` | → `transition(UserDoubleClick)` |
| `QR_START/QR_FRAME/QR_STOP` | → BusinessStart / updateQrImage / BusinessEnd |
| `KEEPER_LINKED` / `REQUEST_KEEPER` | 保活握手（停止/重发） |

---

## 四、状态机（RearDisplayStateMachine，权威）

文件：`presentation/RearDisplayStateMachine.kt`（733 行）。**自 v10.2 定型，非必要不新增改动。**

### 4.1 状态（7 个）

```
OFF / OVERLAY_ONLY / SERVICE_ONLY / OVERLAY_ON_SERVICE /
GESTURE_MODE / OVERLAY_ON_GESTURE / BUSINESS_SERVICE
```

- `GESTURE_MODE` 与 `OFF` 视觉同为纯黑，差异在物理层：OFF 断电，GESTURE_MODE 保电黑屏 + 触控全模追踪。
- `BUSINESS_SERVICE`：模态态——静默吞 OverlayRequest、快照前态（priorStack）、退出时恢复前态或回落最近黑屏态。
- `keepAwakeStates = { GESTURE_MODE, OVERLAY_ON_GESTURE, BUSINESS_SERVICE }`（与用户手动 keepAwake 按 OR 合并）。

### 4.2 事件（sealed class）

```
UserDoubleClick / OverlayRequest(page, durationMs=4000) / OverlayFinished /
ServiceTimeout(占位，永不发出) / UserPresent / UserAway /
ServiceRequest(page?) / ServiceOff / BusinessStart(page) / BusinessEnd
```

### 4.3 构造与关键语义

```kotlin
RearDisplayStateMachine(ctx, host, homePageSupplier: (Display)->ServicePage, keyguardProvider: ()->Boolean)
```

- `isUserPresent = keyguardProvider()`：**每个决策点现查**（不信任广播缓存，修复 v10.1 Bug1）。
- `effectiveUserPresent (euP) = gestureEnabled && isUserPresent`。
- `SleepIntent { NONE, OWNED, PROCESSING }`：统一休眠意图（OWNED=自己发的 SLEEP，PROCESSING=handleDisplayOff 期间防嵌套）。
- `sessionPage`：业务会话页（QR），非空时双击被劫持为业务开关（有解锁门控）。
- `onOccupyChanged(active, page)`：进出 BUSINESS_SERVICE 回调（App 侧做 QR 亮度 prep/restore）。
- 日志：`RDSM: STATE <from> -> <to> | <cause>`（cause=lastTrigger）。

### 4.4 transition 前置规则

1. `UserDoubleClick && sessionPage != null && keyguardProvider() && state != BUSINESS_SERVICE` → `occupyPage(sessionPage)`（业务重入）。
2. `BusinessStart(page)` → sessionPage=page；已占用则替换页，否则 occupyPage。
3. `BusinessEnd` → sessionPage=null；占用中则 exitOccupied(restore=true)。

### 4.5 转移表

| 当前态 | 事件 | 动作 → 目标态 |
|---|---|---|
| OFF | UserDoubleClick / ServiceRequest(page?) | screenOn + showService(home/page) → SERVICE_ONLY |
| OFF | OverlayRequest | screenOn；euP ? (showGestureLayer+showOverlay → OVERLAY_ON_GESTURE) : (showOverlay → OVERLAY_ONLY) |
| OFF | UserPresent | gestureEnabled 时 screenOn+showGestureLayer → GESTURE_MODE |
| OVERLAY_ONLY | OverlayFinished / ServiceOff | dismissOverlay；euP ? (showGestureLayer → GESTURE_MODE) : (screenOff → OFF) |
| OVERLAY_ONLY | ServiceRequest | showService → OVERLAY_ON_SERVICE |
| OVERLAY_ONLY | UserDoubleClick | showService(home) → OVERLAY_ON_SERVICE |
| OVERLAY_ONLY | UserPresent | gestureEnabled 时 showGestureLayer → OVERLAY_ON_GESTURE |
| OVERLAY_ONLY | UserAway | dismissOverlay+screenOff → OFF |
| SERVICE_ONLY | OverlayRequest | showOverlay → OVERLAY_ON_SERVICE |
| SERVICE_ONLY | ServiceRequest | page 非空则 showService（仍在 SERVICE_ONLY） |
| SERVICE_ONLY | ServiceOff / UserDoubleClick / ServiceTimeout | dismissService；euP ? (showGestureLayer → GESTURE_MODE) : (screenOff → OFF) |
| OVERLAY_ON_SERVICE | OverlayFinished | dismissOverlay → SERVICE_ONLY |
| OVERLAY_ON_SERVICE | ServiceOff / UserDoubleClick / ServiceTimeout | dismissOverlay+dismissService；euP ? GESTURE_MODE : OFF |
| GESTURE_MODE | UserDoubleClick / ServiceRequest | dismissGestureLayer + showService → SERVICE_ONLY |
| GESTURE_MODE | OverlayRequest | showOverlay → OVERLAY_ON_GESTURE |
| GESTURE_MODE | UserAway | dismissGestureLayer+screenOff → OFF |
| OVERLAY_ON_GESTURE | OverlayFinished | dismissOverlay → GESTURE_MODE |
| OVERLAY_ON_GESTURE | ServiceRequest | dismissGestureLayer+showService → OVERLAY_ON_SERVICE |
| OVERLAY_ON_GESTURE | ServiceOff | dismissOverlay → GESTURE_MODE |
| OVERLAY_ON_GESTURE | UserDoubleClick | dismissGestureLayer+showService(home) → OVERLAY_ON_SERVICE |
| OVERLAY_ON_GESTURE | UserAway | dismissOverlay+dismissGestureLayer+screenOff → OFF |
| BUSINESS_SERVICE | OverlayRequest | 忽略 |
| BUSINESS_SERVICE | ServiceRequest | 带参替换占用页；空请求忽略 |
| BUSINESS_SERVICE | UserDoubleClick | exitOccupied(restore=false) |
| BUSINESS_SERVICE | ServiceOff | exitOccupied(restore=true) |

### 4.6 独立路径

- `setGestureEnabled(on)`：4 条即时迁移（ON: OFF→GESTURE_MODE / OVERLAY_ONLY→OVERLAY_ON_GESTURE；OFF: GESTURE_MODE→OFF / OVERLAY_ON_GESTURE→OVERLAY_ONLY）。
- `requestServiceOn(page?)` → transition(ServiceRequest)；`requestServiceOccupy(page)` → transition(BusinessStart)；`requestServiceOff()` → BUSINESS_SERVICE 时 exitOccupied(restore=true)，否则 transition(ServiceOff)。
- `handleDisplayOff()`：OWNED 消费返回；否则 `powerSleep = readPowerSleepFlag()`（实时查询 rearsurface_power_sleep，非 0 则广播 POWER_SLEEP_CONSUMED 请 Hook 清除），`forceOff = powerSleep || !euP`。forceOff → dismissAllContent → OFF；否则 screenOn + 按态迁移（OVERLAY_ONLY→OVERLAY_ON_GESTURE、SERVICE_ONLY/OVERLAY_ON_SERVICE→GESTURE_MODE、BUSINESS_SERVICE→exitOccupied(false)）。
- `occupyPage(page)`：快照 priorStack → dismissAllContent → screenOn → showService → BUSINESS_SERVICE → onOccupyChanged(true)。
- `exitOccupied(restore)`：restore ∧ priorStack ∧ isUserPresent 时按快照还原（OFF→OFF、手势/OVERLAY_ONLY→GESTURE_MODE(需 gestureEnabled)、SERVICE 族→showService(stack.page)→SERVICE_ONLY）；否则 euP ? GESTURE_MODE : OFF。
- `screenOn()`：清 sleepIntent（非 PROCESSING）+ 广播 WAKE；`screenOff()`：PROCESSING 直接返回，否则 OWNED + 广播 SLEEP。
- `finalizeStateChange(old)`：唯一收尾（applyKeepAwake → sweepTimers → notifyState/STATE_SYNC）。

---

## 五、Hook 清单（SystemServiceHook.java，注入 system_server）

HookUtil.retry 契约：一个 retry 单元 = 恰好一次 findAndHookMethod；`NotReadyException` 可重试；默认 `DEFAULT_MAX_ATTEMPTS=8`，延迟 `1000L*attempt`（1s,2s,3s…）。每单元经 `HookStatus.report(KEY_SYSTEM, tag, state, reason)` 上报到 `rearsurface_hook_status_system`。

| tag | 目标类.方法 | 签名（before/after） | 行为 |
|---|---|---|---|
| `wms_add_window_begin` | `WindowManagerServiceStub` 实现类.addWindowBegin | (int,int,LayoutParams) before | type==2037 且 displayId<=0 或 ==1 → setResult(false) 放行 |
| `wms_has_permission` | 同上.hasPermission | (String,int,int,int) before | type==2037 && displayId==1 && pkg==TARGET_PKG → setResult(true) |
| `pms_capture` | `PowerManagerService.handleDualScreenCoverEvent` | (boolean,int,String,int) after | 捕获 cachedPms；`!isOn && groupId==1 && reason==4` → markPowerSleep()（写 rearsurface_power_sleep=1） |
| `doubletap_sleep` | `PowerManagerService$BinderService.goToSleepWithDisplayId` | (int,long,int,int) before | displayId==1 && reason==6：非 OFF 则 setResult(null) 阻断；恒 relayUserDoubleClick() |
| `doubletap_wake` | `PowerManagerService$BinderService.wakeUpWithDisplayId` | (long,int,String,String,int) before | displayId==1 && reason==6 && cachedState=="OFF" → relayUserDoubleClick() |
| `proc_lock` | `com.android.server.am.ProcessPolicy.systemReady` | (Context) after | `updateApplicationLockedState(TARGET_PKG, -100, true)` 防 standby 降级 |
| `cover_block` | `DualScreenCoverManager.showCoverView` | (int) before | displayId==1 && coverBlocked → setResult(null)（读 rearsurface_cover_block） |
| `procstate` | `ProcessStateRecord.setCurProcState` + `.setSetProcState` | (int) before | 本包进程 arg 钳制 ≤ 4（PROCESS_STATE_FOREGROUND_SERVICE） |
| `adj` | `ProcessStateRecord.setCurAdj` | (int) before | 本包进程 arg 钳制 ≤ 200（FOREGROUND_SERVICE_ADJ） |
| `greeze_freeze` | `com.miui.server.greeze.power.PolicyMaker.isAllowFreeze` | (int) after | uid==目标 → setResult(0)（CANNOT_FREEZE） |
| `greeze_restrict` | `com.miui.server.greeze.GreezeManagerService.isRestrictReceiver` | (Intent,int,String,int,String) after | calleeUid==目标 → setResult(false) |
| `fg_watcher_focus` | `DisplayContentStubImpl.focusChangedLw` | (int,WindowState,WindowState,DisplayContent) before | displayId==0：锁内仅捕获 fgDisplayContent/fgWmsFromStub，`scheduleSyncScanner()` 延后 |
| `fg_watcher_pwm` | `BaseMiuiPhoneWindowManager.onDefaultDisplayFocusChangedLw` | (WindowState) before | 捕获 fgWms + scheduleSyncScanner |
| `dms_capture` | `DisplayManagerService.getDisplayToken` | (int) after | 捕获 fgDms（QR 截图用） |
| `gesture_capture` | `MiuiSubscreenDoubleTapGesture.onPointerEvent` | (MotionEvent) before | 观察并转发 handleRearTouch（不 setResult） |
| `inject_probe` | `InputManagerService.injectInputEventToTarget` | (InputEvent,int,int,boolean,String[]) | 捕获 imsInstance（确认无 pid==myPid 自注入守卫） |

### 5.1 状态镜像与复位（保活关键）

- `cachedState`（volatile，默认 "OFF"）：由 STATE_SYNC 同步；双击拦截是否生效取决于它。
- `keeperDeathRecipient.binderDied()`：unlinkKeeper + **复位 cachedState="OFF"、gestureCaptureEnabled=false、QR 跟踪态（tracking/qrMissCount/scanning）** + `startApk()`（startService SubScreenService）。不复位会导致进程死亡后系统双击被持续劫持、QR 首帧发 QR_FRAME 而非 QR_START。

### 5.2 Settings.Secure 键

| 键 | 写入方 | 含义 |
|---|---|---|
| `rearsurface_module_active` | Hook(UID 1000) | 模块激活标记 |
| `rearsurface_hook_status_system` | Hook | SystemServiceHook 各单元状态 |
| `rearsurface_hook_status_settings` | SettingsHook | SettingsHook 状态 |
| `rearsurface_power_sleep` | Hook | 电源键息屏标记（App 读，Hook 经 POWER_SLEEP_CONSUMED 清除） |
| `rearsurface_cover_block` | Hook(初读)/App | 防误触开关持久化 |
| `sub_display_screen_brightness_mode` | Hook | 官方背屏自动亮度键（非 rearsurface_ 前缀，勿改） |

> ⚠️ App 进程**无 WRITE_SECURE_SETTINGS 权限**（signature\|privileged），Settings.Secure 只能由 UID 1000 上下文写入。App 只读。

---

## 六、电源 / 亮度 / 保活 / 手势 / QR 细节

### 6.1 电源（PMS BinderService 反射）

```java
// WAKE:  reason=5 不被双击 Hook 拦截
wakeUpWithDisplayId(SystemClock.uptimeMillis(), 5, "android.policy:KEY", "subscreen", 1);
// SLEEP:
goToSleepWithDisplayId(1, SystemClock.uptimeMillis(), 5, 0);
```

- reason 语义：**4=电源键**（写 power_sleep）、**5=模块显式控制**（不拦截）、**6=系统双击**（拦截 relay）。
- PMS 实例捕获依赖 `handleDualScreenCoverEvent` 首次触发（cachedPms==null 空窗期电源/亮度失效，属已知限制）。
- `mBinderService` 为 PMS 私有字段，反射获取。

### 6.2 亮度（DisplayManager 原始 Binder transact）

- 接口令牌（畸形串，勿"修正"）：`"android.view.android.hardware.display.IDisplayManager"`
- 事务码：`16777200`=SET、`16777201`=SET_TRACKING（未用）、`16777202`=GET、`16777214`=RESET_AUTO
- SET Parcel：`writeInterfaceToken(令牌) + writeInt(1) + writeFloat(0.0~1.0)`
- GET 返回 float[4]，`fArr[3]`=当前亮度；失败回退 0.5f
- 自动亮度：写 `sub_display_screen_brightness_mode` 1/0；关闭时附加 transact 16777214

### 6.3 保活（Binder.linkToDeath）

- App `sendKeeperBinder()`：单个 Binder 复用，广播 REGISTER_KEEPER（extra `binder`），未收 KEEPER_LINKED 前按 1s/3s/8s 有界重发。
- Hook `linkKeeper()`：先 unlinkKeeper → isBinderAlive 检查 → linkToDeath；成功发 KEEPER_LINKED；DeadObjectException → startApk。
- Hook receiver 注册后发 REQUEST_KEEPER 拉取 App 补发（弥合 receiver 晚注册窗口）。
- Boot 拉活（handleLoadPackage 内 startApk）因崩溃循环风险**已注释禁用**；完全依赖 linkToDeath + START_STICKY。
- App 端：`SubScreenService` 为前台服务（channel `rearsurface`，specialUse），`START_STICKY`。

### 6.4 手势服务（背屏触控板）

- 数据源：`MiuiSubscreenDoubleTapGesture.onPointerEvent`（背屏触控统一入口，屏幕 OFF 时无 MotionEvent）。
- 门控 `gestureActive()`：`gestureCaptureEnabled ∧ cachedState ∈ {GESTURE_MODE, OVERLAY_ON_GESTURE}`。
- `RearGestureInjector`（SystemServiceHook 内部类）参数：

| 字段 | 代码默认 | GESTURE_CONFIG 键 |
|---|---|---|
| gain | 1.0f | `gain` |
| armThresholdPx | **30f** | `armThreshold`（广播缺省 15f） |
| injectIntervalMs | 16L | `injectInterval` |
| anchorXFrac / anchorYFrac | 0.5f / 0.4f | `anchorX` / `anchorY` |
| synthDeviceId | 0 | `deviceId` |
| invertX / invertY | false | `invertX` / `invertY` |
| suppressThresholdPx | 0f（自动=主屏 touch slop≈26px@520dpi） | `suppressThreshold` |
| injectMode | 2（WAIT_FOR_FINISH） | `injectMode` |

- 注入：`SYNTH_POINTER_ID=0`（**必须 0**，与 shell input 一致；250 会被原生拒绝）；`HandlerThread("RearInjection")` 非阻塞；MOVE 按 16ms 节流；Tier-1 ARM（30px 吞咽点击/长按/双击）、Tier-2 SUPPRESS（UP 位移不足时发 CANCEL 防误触发）。
- 注入通道：首选 `android.hardware.input.InputManager.getInstance().injectInputEvent`，兜底 `imsInstance.injectInputEventToTarget`；`setMotionEventDisplayId(ev, 0)` 指向主屏。
- **AXIS_VSCROLL 方案已否决**（滚轮单位被视图放大，跨视图不一致）。

### 6.5 QR 镜像（v10）

- 门控：`syncScanner`：`want = isDeviceUnlocked() && qrScanEnabled`；**无包白名单**（解锁即扫，包门控因小窗/系统窗口焦点劫持废弃）。
- 扫描线程 `HandlerThread("RearScan")`；idle 0.5fps half-res 全屏捕获 → ZXing `Detector.detect()`（仅找 finder pattern）→ tracking 1fps（half-res 确认 + full-res sourceCrop 裁剪）→ JPEG q90 → QR_START/QR_FRAME。连续 3 帧无码 → QR_STOP → 回 idle。
- `detectQr` 仿射重建：用 3 finder 中心（TL=(3.5,3.5), N 取 bits width）重建码区 AABB，静区 4×modulePx（ISO 下限）；输出 `"QR:x,y,w,h,n"`；失败回退"中心盒+8% 边距"。
- 捕获：`android.window.ScreenCapture.captureDisplay`（`DisplayCaptureArgs.Builder(token).setSourceCrop(...).setSize(...).setCaptureSecureLayers(true).setAllowProtected(true)`）。DMS 实例经 `getDisplayToken` Hook 捕获。
- **锁安全**：focusChangedLw / onDefaultDisplayFocusChangedLw 运行在 WMS 全局锁内，只做廉价字段捕获 + `scheduleSyncScanner()`（合并标志 → 主 looper Handler），禁止锁内广播/Binder/Keyguard 查询（v9.3 死锁教训）。
- 退避：连续 3 次失败（`scanFailStreak`）→ 间隔退避 30s。
- HookStatus 健康上报：`qr_capture`（首败 retry / ≥3 err / 恢复 ok）、`qr_detect`（QR LOCK 报 ok）。
- P1 锁屏竞态：App 侧 qrReceiver 的 QR_START 分支增加 `if (keyguardManager.isKeyguardLocked()) return;`。

---

## 七、App 进程（SubScreenService）

### 7.1 生命周期

1. `onCreate`：instance 赋值 → Rive 初始化 → 通知 channel `rearsurface`（IMPORTANCE_LOW）+ startForeground → keyguardManager → `initStateMachine()` → `restoreKeepAwake()` / `restoreQrScanState()`。
2. 延迟 1000ms：`prepareLaunchHardLogic()`（WAKE + 捕获自动亮度 + AUTO_BRIGHTNESS false + BRIGHTNESS 1.0）+ `requestServiceOn(new LaunchPage())`。
3. 延迟 7000ms：`finishLaunch()` 看门狗（LaunchPage 被提前拆除时兜底）。
4. `sendKeeperBinder()`；注册 6 个接收器。
5. `onStartCommand`：处理 extras（`keepAwake` / `gesture` / `qrScan`，持久化 + 生效）；返回 START_STICKY。
6. `onDestroy`：还原启动/QR 亮度、注销接收器、`presentation.dismiss()`。

### 7.2 启动门面（LaunchPage）

5 秒序列（0→600ms 背景流光淡入、600→1000ms 内容淡入、1000→3600ms 保持、3600→4300ms 内容淡出、4300→5000ms 背景淡出）→ `SubScreenService.onLaunchFinished()` + `requestServiceOn(new DesktopPage())`。`launching` 期间充电 overlay 静默吞。

### 7.3 亮度状态管理

- 启动门面：`prepareLaunchHardLogic` → `finishLaunch` 时 `restoreLaunchBrightnessState()`（原自动亮度 OFF 则先手动 0.5f 再恢复自动开关）。
- QR 占用：`onOccupyChanged` 进入时 `prepareQrBrightness()`（GET_BRIGHTNESS 异步读原亮度 → 关自动 → 亮度 1.0），退出 `restoreQrBrightness()`。
- 亮度回包经 `qrBrightnessMessenger`（what==1 → data["brightness"]）。

### 7.4 SharedPreferences（PREFS_NAME=`rearsurface`）

| 键 | 默认 | 用途 |
|---|---|---|
| `gesture_enabled` | false | 手势总开关 |
| `keep_awake` | false | 保持唤醒 |
| `qr_scan_enabled` | false | 二维码镜像 |
| `cover_block` | true | 防误触 |
| `gesture_gain` | 2.5f | 手势增益（UI） |
| `gesture_invert_x` / `gesture_invert_y` | false | 手势反转 |
| `module_theme_mode` | 3 (System) | 主题 |
| `module_navigation_bar_mode` | 0 (FLOATING) | 导航栏样式 |
| `module_favorite_config_nodes` | — | 未使用 |
| `first_launch_done` | false | 首启引导 |

---

## 八、页面与内容层

### 8.1 ServicePage（全屏应用页，一次一个）

| id | 类 | 状态 |
|---|---|---|
| `desktop` | DesktopPage.kt | 默认桌面（5×9 点阵时钟，Compose Canvas，HH:mm，分钟橙 0xFFFA5A00） |
| `launch` | LaunchPage.kt | 启动门面（5s 流光品牌页） |
| `qr` | QRCodePage.kt | 业务占位页（纯白 + 406×406 码 + OFFSET_X_PX=130 右移避后摄，静区 80px，N/(N+8) 剥离裁剪静区） |
| `dashboard` | DashboardPage.kt | **未注册不可达**（procfs/sysfs 监控，业务保留） |
| `debug` | ScreenViewDebug.java | **未注册不可达**（cutout/圆角标定，业务保留） |

切换顺序（强制）：`onDetach(旧) → removeAllViews → addView(新) → onAttach(新)`。

### 8.2 OverlayPage（叠加通知页，0..N）

| id | 类 | 状态 |
|---|---|---|
| `charging` | Charging.kt | Rive 充电动画（raw/charging.riv，570×90 顶中，4s 自动移除；文本 run `battery`/`status` 在 createView 后 `setTextRunValue` 注入一次，不实时刷新） |

---

## 九、SettingsHook（注入 com.android.settings）

- 目标：`miui.intent.action.rearscreen_setting`（ThemeManager 背屏设置深链）。
- 实现：① Hook `Activity.startActivityForResult` / `startActivity`(×2) 三个入口，命中该 action 时替换 intent 为 `top.mlyr.rearsurface/.MainActivity` + `open_tab=config`；② Hook `MiuiSettings.updateHeaderList`，将官方"妙想背屏" header 改名为"背屏设置"（title 写字符串、titleRes 清零）。
- MainActivity 读 `open_tab` extra 决定初始 tab（热启动经 onNewIntent，singleTop）。

---

## 十、UI 层（Compose 控制面板）

- `MainActivity`：三 Tab（home/config/about）String 路由 + AnimatedContent；首启引导 FirstLaunchDialog（5s 倒计时 + 通知权限请求）；`startForegroundService(SubScreenService)` 常驻。
- `ConfigScreen`：模块激活检测（读 rearsurface_module_active）、Hook 状态卡（每 5s 轮询 rearsurface_hook_status_*）、亮度滑块/自动亮度/keep-awake/防误触/手势/QR 开关（经 §3.1 广播 + startService extra）、GET_BRIGHTNESS requestId 防乱序、主题/导航栏样式选择器、官方背屏截屏深链。
- 导航栏：`FloatingBottomBar`（阻尼拖拽玻璃胶囊，FLOATING / FLOATING_GLASS 两模式）+ `RearNavigationBar` 3 Tab。
- 主题：`AppThemeMode { MIUIX_SYSTEM(3), MIUIX_LIGHT(0), MIUIX_DARK(1) }`。
- 图标：`AppIcons` 13 个手写 ImageVector（替代 material-icons-extended，减 35.7MB）。
- HomeScreen：预留空页。

---

## 十一、关键纪律红线

1. **锁内禁止广播 / Binder / Keyguard 查询**：WMS 全局锁（focusChangedLw）与 PMS.mLock（handleDualScreenCoverEvent after）内——PMS 锁内只能写 Settings.Secure（markPowerSleep）；WMS 锁内只做廉价字段捕获。违反会死锁 system_server（v9.3 真实事故：需长按 12s 强制关机）。
2. **跨进程字符串契约**：广播 Action、Settings.Secure 键、`TARGET_PKG`、组件全限定名，改动同一次提交两端同步。
3. **改 SystemServiceHook.java 必须完全重启手机**；判断新旧版本看日志格式（CAP/Scan/QR LOCK）。
4. **Settings.Secure 对普通 App 只读**（WRITE_SECURE_SETTINGS 为 signature|privileged），写入必须在 UID 1000。
5. **编码纪律（AGENTS_1）**：代码注释英文、用户可见文案走 strings.xml、写文件 UTF-8 无 BOM、字节级+内容级双轨校验、禁止对含中文资源文件整文件重写。
6. **状态机稳定性契约（v10.2）**：非必要不触碰；新业务走既有事件（BusinessStart/BusinessEnd 已是通用会话事件）；改动必须同步本文 §4.5 转移表。
7. **双击语义**：reason=6 是系统双击（拦截 relay）、reason=5 是模块显式控制、reason=4 是电源键。
8. **Hook 单元契约**：一个 retry 单元 = 一次 findAndHookMethod；`NotReadyException` 视为可重试。

---

## 十二、当前已知遗留（截至 2026-08-06）

| 编号 | 描述 | 严重度 |
|---|---|---|
| M4 | `RearGestureInjector.reset()` 在 gate 翻转时 post UP 与排队 DOWN/MOVE 乱序（建议 reset 时清注入队列或加序列号） | 疑似 bug |
| P2 | `qrMissCount`/`scanFailStreak` 非 volatile（主线程/binder 线程/扫描线程跨线程读写） | 低 |
| P3 | `displayCode` 的 N/(N+8) 重裁依赖裁剪契约；`sendQrCrop` 边缘 clamp 破坏对称（支付码通常居中） | 低 |
| P4 | QR 亮度 GET_BRIGHTNESS 无 requestId，上一会话迟到回包可能覆盖捕获值 | 低 |
| P5 | `qr_detect` HookStatus 只报 ok，解码持续失败无状态 | 低 |
| — | PMS 实例捕获依赖首次背屏事件（cachedPms==null 空窗期电源/亮度失效） | 已知限制 |
| — | 应用安装/force-stop 后首次 startService 被 stopped state 拒绝，需手动打开一次 | 已知限制 |
| — | 电源键强制息屏不可阻止（需 SleepToken+DreamService+platform 签名）；AOD 不可实现 | 硬边界 |
