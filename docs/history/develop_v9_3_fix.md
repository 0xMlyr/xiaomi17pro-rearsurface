# SubDashboard v9.3 — 状态机业务入口补全 + powerSleep 修复

> **⚠️ 状态标记（2026-08-06）**：本文 v9.3.2 审计列出的 H3/H4 已修复；"v8.4.1 手势通知/悬浮横幅"确认不存在（文档超前）的结论仍成立；死代码清单（`DashboardPage`/`ScreenViewDebug` 未注册、`ServiceTimeout` 占位、`ArtSwapContent` 等）与当前代码相符，可作清理依据。本文自身是历史审计记录，状态机现状以 `docs/ref/REFERENCE.md` 为准。

> 日期：2026-08-04
> 本文档记录 v9.2 之后的一轮代码审计与修复：状态机"业务主动控制入口"的补全（`requestServiceOn` / `requestServiceOff`）、快捷亮屏/息屏按钮修复，以及 `powerSleep` flag 从"潜伏从未生效"到"死锁事故"再到"最终修复"的完整历程。

---

## 一、背景：全量代码审计发现

对状态机（`RearDisplayStateMachine.kt`，489 行）与整体架构的复盘审计发现两类实质问题。

### 1.1 状态机缺少"业务主动控制"入口（架构缺口）

**现象**：ConfigScreen 的 ToSleep / WakeUp 按钮按下无任何可见效果（背屏不亮、不灭）。

**根因**（深入分析）：
1. 状态机 Event 集合只建模**"外部世界"**——`UserDoubleClick` / `OverlayRequest` / `OverlayFinished` / `UserPresent` / `UserAway`，没有任何表达"内部业务因自身需要想亮屏/熄屏"的事件。v7 设计宣言"页面只能向状态机请求"**从未落地请求通道**。
2. v7 时代按钮发 `EVENT_USER_DOUBLE_CLICK` 恰好映射 **4 态翻转语义**（OFF↔SERVICE_ONLY），歪打正着可用；v8 六态化 + Keyguard 驱动后双击语义被重新定义为"服务页↔手势模式"切换，业务借用该事件不再表达"我要亮/灭"。
3. 尝试直连 `WAKE`/`SLEEP` 广播（绕过状态机）：亮屏只点亮物理屏幕、不创建内容（状态机仍 OFF → 纯黑 BackgroundLayer → 视觉无效果）；熄屏被 `handleDisplayOff` 的意图判定（`pendingScreenOff` 未置位 → 视为系统熄屏 → euP 时立即 `screenOn()` 拉回）驳回。

**设计定案**（本轮确立的最终目标）：
- `GESTURE_MODE` 与 `OFF` 在视觉上**完全无区分**（均为纯黑）——手势功能是纯内部触摸映射，无可见背屏内容
- `OVERLAY_ON_GESTURE` 与 `OVERLAY_ONLY` 在视觉上**完全无区分**
- 差异只在物理层：OFF 断电（触控 IC 低功耗扫描），GESTURE_MODE 保电黑屏（触控 IC 全模追踪，手势映射可用）

### 1.2 `powerSleep` flag 失效（v7.1 潜伏 bug）

`subscreen_power_sleep` flag 用于区分"电源键熄屏"与"系统超时熄屏"，避免 `handleDisplayOff` 的 hDO+ 分支把背屏重新点亮。审计与修复过程中发现它**从未真正生效**（详见第三节）。

---

## 二、变更 1：状态机业务请求 API

### 2.1 Event 扩展

```kotlin
sealed class Event {
    ...
    data class ServiceRequest(val page: ServicePage? = null) : Event()  // 业务请求显示服务页
    data object ServiceOff : Event()                                    // 业务请求收束黑屏
}
```

### 2.2 公共 API（App 侧业务入口）

```kotlin
/** 唤起背屏并显示指定服务页（默认 homePageSupplier → DesktopPage） */
fun requestServiceOn(page: ServicePage? = null) { transition(Event.ServiceRequest(page)) }

/** 收束一切内容，落入黑屏态（euP 裁决保电/断电） */
fun requestServiceOff() { transition(Event.ServiceOff) }
```

入口经 `SubScreenService` 静态方法暴露（`requestServiceOn()` / `requestServiceOn(ServicePage)` / `requestServiceOff()`），ConfigScreen 按钮直接调用，**不再伪造广播、不再直连 hook**——v7"状态机 → hook → PMS"单向链路保持不变。

### 2.3 转移语义

**`ServiceRequest(page)`** —— 业务明确要内容，无条件进内容态（不受 euP 否决）：

| 当前状态 | 下一状态 | 动作 |
|---|---|---|
| OFF | SERVICE_ONLY | `screenOn()` + `showService(page ?: homePageSupplier)` |
| OVERLAY_ONLY | OVERLAY_ON_SERVICE | `showService`（保留 overlay + 4s 定时器） |
| GESTURE_MODE | SERVICE_ONLY | `dismissGestureLayer()` + `showService` |
| OVERLAY_ON_GESTURE | OVERLAY_ON_SERVICE | `dismissGestureLayer()` + `showService`（保留 overlay） |
| SERVICE_ONLY / OVERLAY_ON_SERVICE | 不变 | `showService`（`ServicePageManager.switchTo` 同 id 短路 → no-op） |

**`ServiceOff`** —— 收束一切，目标由 `effectiveUserPresent` 裁决：

| 当前状态 | 动作 | 下一（euP） | 下一（!euP） |
|---|---|---|---|
| OFF | no-op | OFF | OFF |
| OVERLAY_ONLY | `dismissOverlay()` | GESTURE_MODE（`showGestureLayer`） | OFF（`screenOff`） |
| SERVICE_ONLY | `dismissService()` | GESTURE_MODE | OFF |
| OVERLAY_ON_SERVICE | `dismissOverlay()` + `dismissService()` | GESTURE_MODE | OFF |
| GESTURE_MODE | no-op | GESTURE_MODE | — |
| OVERLAY_ON_GESTURE | `dismissOverlay()` | GESTURE_MODE | OFF |

关键细节：
- euP 分支**不调用 `screenOff()`/`screenOn()`**（屏幕本就亮着，收掉内容层直接落 GESTURE 族）；`applyKeepAwake` 自动补 `FLAG_KEEP_SCREEN_ON` 防超时断电
- !euP 分支先收束 OFF 再 `screenOff()`（`pendingScreenOff` 置位，`handleDisplayOff` 不拉回）
- 收束动作与 `handleDisplayOff` forceOff 分支逐格相同 → 提取 `dismissAllContent()` 共用
- `ServiceOff` 与 `UserDoubleClick` 的 SERVICE_ONLY 分支行为一致（euP ? GESTURE_MODE : OFF），但保留独立事件——业务意图不被用户手势语义绑架

### 2.4 配套修改

- **`screenOn()` 清 `pendingScreenOff`**（前置修复）：防止 `requestServiceOff(!euP)` 后快速 `requestServiceOn` 导致 flag 残留，吞掉后续系统超时熄屏
- **ServicePage 一次性实例契约**：`requestServiceOn(page)` 每次传新实例（或默认 supplier），状态机不缓存；文档化为页面契约

### 2.5 按钮修复

`ConfigScreen.kt`：

| 按钮 | 原行为 | 现行为 |
|---|---|---|
| ToSleep（改名"快捷息屏"） | 发 `EVENT_USER_DOUBLE_CLICK`（toggle，语义错乱） | `SubScreenService.requestServiceOff()` |
| WakeUp（改名"快捷亮屏"） | 同上 | `SubScreenService.requestServiceOn()` |

字符串资源 `config_to_sleep` / `config_wake_up` 分别改为"快捷息屏" / "快捷亮屏"。

---

## 三、变更 2：W3 `powerSleep` 三阶段修复

### 3.1 问题机理

原实现（v7.1）：hook 在 `BinderService.goToSleep`（reason==4）after 写 `subscreen_power_sleep=1`；RDSM 在 `handleDisplayOff` 读后清零，据此判定 `forceOff`。

粘滞根因：**写触发（电源键按下）与消费触发（背屏熄屏事件）在"背屏已灭时按电源键"等场景解耦** → flag 写入无消费 → 残留污染后续超时判定。

### 3.2 阶段一：方案 B —— 写时机迁移到 `handleDualScreenCoverEvent`

写 flag 从 `goToSleep` hook 迁移到 `handleDualScreenCoverEvent` after，仅当 `!isOn && groupId == 1 && reason == 4`（背屏电源键熄屏）时写。实机日志确认 `reason==4` 假设成立（`POWER_SLEEP: flag written`），但 RDSM 仍读到 `powerSleep=false`。

### 3.3 阶段二：诊断 —— 真凶是"清零权限"而非读取缓存

先怀疑 `Settings.Secure.getInt` 的 NameValueCache 缓存时序，改 `ContentResolver.query` 实时读，仍 false；加诊断日志后得到决定性证据：

```
readPowerSleepFlag: cursor=1          ← query 成功，1 行
readPowerSleepFlag: value=1           ← 读到 flag=1！读取通道正常
readPowerSleepFlag: exception=SecurityException
    Permission denial, must have one of: [android.permission.WRITE_SECURE_SETTINGS]
```

**根因**：App 读到 `value=1` 后执行 `putInt(0)` **清零**——该**写操作**需要 `WRITE_SECURE_SETTINGS`（signature|privileged），普通 App 无此权限 → SecurityException → 被 catch 吞掉 → 方法返回 false。**`powerSleep` 的读取一直正常，但"读后清零"这个写动作使整个方法失败，v7.1 以来该机制从未真正生效。**

### 3.4 阶段三：死锁事故与最终修复

**事故**：尝试"纯广播 + App 内存标志"方案时，在 `handleDualScreenCoverEvent` after 内 `sendBroadcast`，实机按下电源键 → **system_server 双锁死锁 → 系统卡死黑屏、指纹无响应**，需长按 12s 强制关机。

**死锁机理**：

```
PMS 线程：持 PMS.mLock（sleepPowerGroupLocked 持锁调用 handleDualScreenCoverEvent）
          → after hook → sendBroadcast → Binder 到 AMS（阻塞等待返回）
AMS 线程：处理 broadcastIntent 持 AMS 锁 → 广播投递/进程调度反向索取 PMS.mLock
          → 互相等待 → 死锁
```

**为何此前各处广播安全**（关键对照）：

| 位置 | 是否持 PMS.mLock | 结论 |
|---|---|---|
| `relayUserDoubleClick`（`goToSleepWithDisplayId`/`wakeUpWithDisplayId` **before** hook） | 否（before hook 在方法入口，锁内代码未执行） | sendBroadcast 安全 |
| v7.1 `markPowerSleep`（`BinderService.goToSleep` **after** hook） | 否（after hook 在 synchronized 块退出后） | 安全 |
| **迁移后的 `markPowerSleep`（`handleDualScreenCoverEvent` after）** | **是**（被 `wakePowerGroupLocked`/`sleepPowerGroupLocked` 持锁调用） | **sendBroadcast 死锁** |

**教训**：`handleDualScreenCoverEvent` 回调运行在 PMS 锁内，**禁止任何走 AMS 的 Binder 调用（广播）**；`Settings.Secure` 写走 SettingsProvider（独立进程，不依赖 AMS/PMS 锁）在锁内是安全的。

### 3.5 最终方案（已实施）

所有 Binder 交互均在无锁上下文，时序有保证：

```
[PMS 锁内]       hook: Settings.putInt(subscreen_power_sleep, 1)      ← 安全（SettingsProvider 独立进程）
[App 进程]       RDSM: query 实时读到 1 → 发 POWER_SLEEP_CONSUMED 广播  ← 安全（App 无锁）
                 → 返回 true（powerSleep=true）
[hook receiver]  收 POWER_SLEEP_CONSUMED → Settings.putInt(0)          ← 安全（receiver 上下文无 PMS 锁，与 WAKE/SLEEP receiver 同级）
```

- App 不再自行清零（无 `WRITE_SECURE_SETTINGS`），改为广播通知 hook 清零
- 时序保证：Settings 写在屏幕熄灭之前，App 读已验证能拿到 1（实测 48ms 间隔读到）
- 写→读→清 全链路无 AMS 锁交叉

---

## 四、变更文件清单

```
LSPound Module/app/src/main/java/top/mlyr/subscreen/
├── presentation/RearDisplayStateMachine.kt
│   ├── Event 新增 ServiceRequest(page) / ServiceOff
│   ├── 六态转移分支 + dismissAllContent() 提取
│   ├── requestServiceOn(page=null) / requestServiceOff() 公共 API
│   ├── screenOn() 清 pendingScreenOff
│   └── readPowerSleepFlag() 实时 query 读 + 发 POWER_SLEEP_CONSUMED 广播
├── SubScreenService.java
│   └── 静态入口 requestServiceOn() / requestServiceOn(ServicePage) / requestServiceOff()
├── ui/screen/ConfigScreen.kt
│   └── 快捷息屏/快捷亮屏按钮改调静态入口（不再发 EVENT_USER_DOUBLE_CLICK / WAKE / SLEEP）
└── SubscreenHook.java
    ├── markPowerSleep()：写时机迁移到 handleDualScreenCoverEvent（!isOn && groupId==1 && reason==4）
    │   → 仅写 Settings（PMS 锁内禁止广播，注释记录死锁教训）
    └── 新增 POWER_SLEEP_CONSUMED action + clearPowerSleepFlag()
res/values/strings.xml
    └── config_to_sleep="快捷息屏" / config_wake_up="快捷亮屏"
```

---

## 五、验证

- 构建 `BUILD SUCCESSFUL`，`adb install -r` 成功
- **requestServiceOn/Off 手动测试完全符合预期**：
  - 解锁+手势开 → 快捷息屏 → `ServiceOff → GESTURE_MODE`（黑屏、触摸映射存活）
  - 锁屏 → 快捷息屏 → `→ OFF`（断电）
  - 快捷亮屏 → `ServiceRequest from OFF → SERVICE_ONLY`（时钟上屏）
  - 快速交替点击 → 状态与屏幕一致（`pendingScreenOff` 修复生效）
- **powerSleep 修复后（已实机确认）**：电源键 → `handleDisplayOff powerSleep=true forceOff=true` → 直接收束 OFF，无多余 WAKE，背屏一次断电不拉回
- **死锁修复（已实机确认）**：电源键操作不再导致系统卡死（此前的卡死黑屏/指纹失灵/强制关机已随本轮修复消除）

---

## 六、经验教训

1. **PMS 锁内回调（`handleDualScreenCoverEvent` 等）禁止广播**——AMS 锁 <-> PMS 锁交叉会直接卡死 system_server。锁内只能做不依赖 AMS/PMS 的调用（如 SettingsProvider）。
2. **Hook 回调的锁上下文要逐点标注**：`goToSleepWithDisplayId` before（无锁）与 `handleDualScreenCoverEvent` after（持锁）性质完全不同，同样的 `sendBroadcast` 前者安全后者致命。
3. **`Settings.Secure` 对普通 App 是"可读不可写"**：`WRITE_SECURE_SETTINGS` 是 signature|privileged 权限。跨进程"写后清零"类设计，写方与清零方都必须是 system_server（或借道无锁广播）。
4. **"读后清零"异常会被静默吞掉造成假失败**：`catch { false }` 掩盖了 SecurityException，使 `powerSleep` 失效了多个版本无人察觉——诊断日志（打印 cursor/value/异常）在此类问题排查中必不可少。
5. **业务意图不应借用用户手势事件**：`EVENT_USER_DOUBLE_CLICK` 的语义随状态模型演进而变化（4 态翻转 → 6 态切换），业务借用必然在未来某次重构中失效。业务控制背屏必须有独立、稳定的语义入口（`ServiceRequest`/`ServiceOff`）。

---

# v9.3.2 追加：全量代码审计问题清单与后续处理

> 日期：2026-08-05
> 对全量源码（43 文件，Java/Kotlin 有效 ~6800 行）做了一次系统审计，随后逐条与开发者确认定性并落地修复。本节约分两部分：**审计结论汇总**（含与 read_for_agnet 各文档的差异核验）与**已实施修复**。

---

## 一、审计问题清单与逐条裁决

### H 级（高优先级候选）

| 编号 | 问题 | 裁决 | 处置 |
|---|---|---|---|
| H1 | `isUserPresent` 陈旧 → 手势态无法退出 → 背屏常亮 | **降级 LOW** | 实测归因：主屏超时熄屏时 keyguard 同步锁定，`screenOffReceiver` 的 1s 窗口内 `isKeyguardLocked()==true` → `UserAway` → 状态机收束 OFF。推导的"陈旧 true"依赖"熄屏不锁 keyguard"的窄配置，实测配置由系统行为天然兜住。仅留防御性备忘：若日后加固，可在 `handleDisplayOff` 的 forceOff 分支引入"主屏 ON 状态门控"（只用于收束路径，不碰进入路径，避免 AOD/DOZE 抖动） |
| H2 | 启动/keeper 拉起时 Launch 动画无条件 `screenOn()` → 背屏无故亮 3s | **既定设计** | 核实通过：Launch 走标准 Overlay 生命周期，3s 后 `OverlayFinished` 由状态机拉回——`!euP` 落 OFF、`euP` 落 GESTURE_MODE（正确设计态），无"亮后不熄"。动画目的即显式提示"应用已启动/重启" |
| H3 | `DeviceConfigTools.deviceName` 主线程阻塞执行 `su`（About 页组合期）→ ANR 风险 | **确认 bug，已修复** | 见第二节 |
| H4 | force-stop 后 hook `cachedState` 静态残留活跃态 → 双击既唤不出内容也关不掉背屏（reason=6 SLEEP 被 `cachedState != "OFF"` 阻断） | **确认 bug，已修复** | 见第二节 |

### M 级（中优先级）

| 编号 | 问题 | 裁决 | 处置 |
|---|---|---|---|
| M1 | 手势观察层在 InputReader 线程同步 `sendBroadcast`（25ms 节流）；且观察/注入共用 `gestureCaptureEnabled` 单一开关，与注释 "each gated separately" 不符 | **疑似 bug，待处理** | 两点：① 观察层广播应 offload 到注入 HandlerThread；② 注释与实现不符应修注释或拆旗标。当前 UI 仅一个"背屏手势"开关，耦合是语义自然结果；生产手势开启时 GESTURE_EVENT 广播流属无效负载，应仅在调试观察时发送 |
| M2 | 手势模式下系统双击检测与触摸转发冲突 | **实质已解决（既定设计）** | 双击是退出手势模式的必要显式动作，不可移除。手势模式目标转发内容仅为滑动：单击/长按/双击在 ARM 阈值内本地静默吞掉，双击另行处理（GESTURE_MODE→SERVICE_ONLY）。语义正交，无冲突。v8.4 文档中"手势模式禁用系统双击（`setBackscreenDoubleTapEnable`）"的后续方向**作废** |
| M3 | `setCurProcState` guard 在 system_server 热路径做反射（2 次 Field.get + equals） | **降级 LOW，文档记录** | 字段查找已缓存、JIT 内联 Field.get，单次 ~50-150ns，按 100 次/秒计 ≈ 20µs/秒，可忽略。真正大头是 LSPosed hook 分发固有开销，无法规避。维持现状 |
| M4 | `RearGestureInjector.reset()` 在 gate 翻转时 post UP，可能与排队中的 DOWN/MOVE 乱序 | **疑似 bug，待处理** | reset 时应清空注入队列或加序列号 |
| M5 | 手势层显示 "GESTURE" 文字，与 v9.3"纯黑无区分"表述矛盾 | **既定设计** | 调试期显示文字方便观察；最终方案移除文字显示纯黑即可。纯黑后 GESTURE_MODE 与 OFF 视觉零区分，注意"手势是否激活"无反馈——v8.4.1 设计的通知/悬浮横幅在当前代码中不存在（文档超前），后续需补或明示取舍 |

### D 级（死代码 / 清理项）

| 项 | 裁决 |
|---|---|
| `DashboardPage.kt` / `ScreenViewDebug.java` 未注册（v6 移除 Cycle Page 后不可达） | 业务保留：当前主要 servicepage 尚未开发，自然无切换机制 |
| `ServiceTimeout` 事件 / `serviceTimeout` / `cancelServiceTimeout` | 占位：超时息屏是 OS 系统实现，非代码主动驱动，永不发出。留作符号 |
| `PrefsManager.getRequirementValue` / `BlurExt.rememberBlurBackdrop` / `PageUtils.BlurredBar` / `ArtMotion.ArtSwapContent` / `OverlayPageManager.dismissAll`/`isShowing` / `ServicePageManager.getCurrentId` / `ColorBlendToken.Overlay_Thin_Dark`/`Pured_Regular_Dark` | 真·零调用，可安全清理 |
| v7 文档记载的 `SubscreenHook.sendToApk` 死代码 | 当前代码中已不存在，无需处理 |

### 文档-代码差异核验（以当前代码为准）

| 文档声称 | 当前代码实际 |
|---|---|
| v8.4.1：手势状态通知 + 悬浮横幅 + 快捷开关已实现 | **不存在**。`SubScreenService` 无 `showGestureNotification`/无 `subdashboard_gesture` 通道。已回退或文档超前 |
| README：充电动画"电量百分比实时文字注入" | `Charging.kt` 仅在 createView 注入一次 pct，电量变化不刷新已显示 overlay |
| v8.4：观察/注入 "each gated separately" | 同一 `gestureCaptureEnabled` boolean |
| v9.3：GESTURE_MODE 纯黑无区分 | 显示 "GESTURE" 文本（调试遗留，既定） |

---

## 二、已实施修复

### 修复 1（H3）：`DeviceConfigTools` 主线程 `su` 阻塞 → IO 异步化

**根因**：`DeviceConfigTools.deviceName` 是 `by lazy`，About 页组合期访问时在**主线程**执行 `Runtime.exec("su") + waitFor()`，可阻塞数秒触发 ANR。同仓库 `ConfigScreen` 的 root 检测已正确放 `Dispatchers.IO`，About 页未同步处理。

**变更**：

```
DeviceConfigTools.kt
  - 移除阻塞的 `val deviceName by lazy { ... }`（消除再触发隐患）
  + 新增 `suspend fun fetchDeviceName(): String = withContext(Dispatchers.IO) { ... }`
AboutScreen.kt  AboutDeviceInfoCard
  + `var deviceName by remember { mutableStateOf<String?>(null) }`
  + `LaunchedEffect(Unit) { deviceName = DeviceConfigTools.fetchDeviceName() }`
  + 加载中显示占位符 "…"
```

### 修复 2（H4）：force-stop 后双击被 hook 阻断 → `binderDied` 复位镜像状态

**根因**：hook 的 `cachedState` 是静态镜像。App 进程死亡（含 force-stop，stopped state 使 keeper `startService` 被 AMS 静默拒绝、App 无法自愈）时，`cachedState` 残留活跃态 → `goToSleepWithDisplayId` hook 的 `cachedState != "OFF"` 条件持续阻断系统双击 SLEEP → 背屏双击只能唤醒（`wakeUpWithDisplayId` hook 不 block）却无法熄灭，停在"亮的空白屏"。

**变更**（`SubscreenHook.java` `keeperDeathRecipient.binderDied()`）：

```java
// App 进程死亡，其状态机已不存在。复位 hook 侧镜像到中性 OFF，
// 否则双击 SLEEP 阻断（cachedState != "OFF"）会持续劫持系统双击，
// 即使已无内容渲染，用户也失去背屏手动控制权。
// App 重启后由 STATE_SYNC 重新同步，复位永远自愈。
cachedState = "OFF";
gestureCaptureEnabled = false;
gestureTracking = false;
```

**注意**：H4 改的是 `SubscreenHook.java`（system_server 注入），**需完全重启手机生效**。H3 为纯 App 层，`force-stop + start` 即可。

---

## 三、验证

- `assembleDebug` BUILD SUCCESSFUL（R8 minify 通过，keep 规则未受影响）
- `adb install -r app-debug.apk` Success（device ffe270c8）
- H3：About 页设备名异步加载，UI 不再被 `su` 阻塞
- H4：待重启手机后验证——force-stop 模块后，背屏双击应恢复系统原生熄屏控制

---

*本文档基于 v9.3 后一轮全量代码审计会话记录整理。核心产出：H1 实测归因（keyguard-at-screen-off 天然兜底）、H3/H4 两处修复落地、M2/M5 设计定案、死代码清理清单与文档差异核验。*
