# 背屏双击失效根因分析报告 — MIUI GreezeManager 冻结机制

> **⚠️ 状态标记（2026-08-06）**：本文报告的根因（Greeze 广播缓存）**已在 v8.3 修复**（`PolicyMaker.isAllowFreeze` + `GreezeManagerService.isRestrictReceiver` 两个 Hook 豁免，见 `docs/ref/REFERENCE.md`）。文中"修复方向"一节已被实现；本文作为根因取证记录仍有参考价值，但不再代表当前存在该 Bug。

> 日期：2026-08-03
> 设备：Xiaomi 17 Pro (25098PN5AC)，Android 16 (SDK 36)，HyperOS 3.0.315.0，KernelSU，LSPosed
> 模块：SubDashboard (top.mlyr.subscreencenter / uid 10384)
>
> **本文档严格区分"已验证的客观事实"与"有效推断"。**
> - **【事实】**：有设备实证（logcat / dumpsys / getevent 原始输出）支撑，可复现。
> - **【推断】**：由事实推导、有逻辑支撑但未经完全隔离验证，明确标注。
>
> 所有时间戳为 adb 会话内 logcat 时间。

---

## 0. 摘要

主屏锁屏息屏约 10 秒后，背屏双击完全失效。经实机逐环节排查，硬件唤醒、手势识别、Hook relay 全部正常；**唯一断链点是 system_server → App 的 `EVENT_USER_DOUBLE_CLICK` 广播被 MIUI GreezeManager 判定为"需缓存"而拒投**，导致 App 永远收不到双击事件、状态机不运转、时钟不上屏。App 进程本身存活（FGS、adj=200、不在 cgroup freezer 内），但被 Greeze 逻辑视为"广播需缓存 + 输入需挂起"的目标。主屏点亮（如插电）会触发 `GreezeManager: THAW`，广播立即放行，双击立刻恢复——这已被用户实机观察证实。

---

## 1. 问题现象

| 项 | 描述 |
|---|---|
| 触发 | 主屏超时 或 电源键 → 锁屏息屏 |
| 时延 | 稍等约 10 秒后 |
| 症状 | 背屏双击不再响应（屏幕不亮或闪亮后即黑，时钟不上屏） |
| 恢复 | 点亮主屏（解锁 / 插电 / 电源键）后双击恢复 |
| 备注 | 官方应用 com.xiaomi.subscreencenter 运行与否，现象一致 |
| 排除 | 亮度轮询不是病因（移除后问题依旧） |

---

## 2. 探索过程（方法与时间线）

1. **静态排摸**（仅讨论阶段）：建立双击→亮屏的三环节链路模型（硬件 KEY_WAKEUP → Hook relay → App 状态机），提出"Greeze 冻结 App"假设。
2. **用户反证**：充电时 Overlay 动画正常播放 → 推断 App 进程存活、广播链路通 → 初判否定"进程被冻结"。
3. **实机取证（本会话）**：
   - `dumpsys display / power`：Display #1 `state=OFF` 但 `committedState=ON`，PowerGroup 1 `wakefulness=DOZING`，存在 `"Display-off"` sleep token。
   - `dumpsys input`：**本模块 Presentation 窗口 `a646fb8` 输入通道 ANR**（`responsive=false`，WaitQueue 积压 74s 前的 DOWN/UP），`dumpsys activity lastanr` 确认输入分发超时。
   - 进程检查：pid 9361 存活，`state: cur=FGS`、`oom: curRaw=200`、`isFrozen=false`、无 freezer cgroup，主线程 3s 内 0 CPU。
   - `getevent /dev/input/event7`：双击产生完整 MotionEvent 流（BTN_TOUCH + ABS_MT_POSITION + TRACKING_ID）。
   - `logcat`：捕获 KEY_WAKEUP 产生、`PowerGroup: Waking up`、`SurfaceFlinger On(2)`、`MiuiSubscreenDoubleTapGesture: subscreen double tap`、Hook `relayUserDoubleClick` 触发，以及 **`BroadcastQueue: Greezer Denial ... need cached broadcast`**。
   - 广播注入测试：以 shell (uid 2000) 直接 `am broadcast` 发 `EVENT_USER_DOUBLE_CLICK`，仍被 Greezer 拒投。
   - 充电模拟：`cmd battery set ac 1` → 主屏被唤醒 → **`GreezeManager: THAW uid = 10384 reason : screen on`** → 用户实机观察到双击立即恢复、像素时钟上屏；主屏再灭后再次失效。

---

## 3. 已验证的客观事实（设备实证）

### 3.1 硬件唤醒链路正常
- 【事实】`MiuiInputKeyEventLog: keyCode:224 down:true ... isScreenOn:false keyguardActive:true` —— KEYCODE_WAKEUP(224) 被系统收到。
- 【事实】`PowerGroup: Waking up power group from Asleep (groupId=1, uid=1000, reason=WAKE_REASON_WAKE_KEY, details=android.policy:KEY)`。
- 【事实】`SurfaceFlinger: Finished setting power mode On(2) on physical display 4630946949513469332` —— 背屏硬件被点亮。
- 【事实】`getevent` 显示触控设备 `/dev/input/event7` (Xiaomi_Touch_Input_1, X=0..90399, Y=0..57199) 输出全量轨迹 MotionEvent —— 触控 IC 处于全量追踪模式（视同屏亮），而非 OFF 态低功耗 KEY_WAKEUP 扫描。

### 3.2 手势识别与 PMS 调用正常
- 【事实】`MiuiSubscreenDoubleTapGesture: subscreen double tap` 日志出现。
- 【事实】`PowerManagerService: goToSleepInternal[groupId =1] ... reason: sleep_button`、`DualScreenCoverManager: Display 1 turned OFF normally, reason: sleep_button, details: dozeSource`、`PowerGroup: Powering off display group due to sleep_button (groupId=1)`。
- 【推断】`goToSleepWithDisplayId` Hook 未拦截该次 sleep（Hook 仅在 `!"OFF".equals(cachedState)` 时 `param.setResult(null)`），据此**推断 Hook 侧 `cachedState == "OFF"`**（间接证据：sleep 实际执行了）。

### 3.3 Hook relay 正常触发
- 【事实】日志出现两次 relay：
  - `SubscreenHook$4.beforeHookedMethod:168`（goToSleepWithDisplayId hook）→ `SubscreenHook.relayUserDoubleClick:399`
  - `SubscreenHook$5.beforeHookedMethod:185`（wakeUpWithDisplayId hook）→ `SubscreenHook.relayUserDoubleClick:399`
- 【事实】relay 广播携带 `flg=0x10000010`（含 `FLAG_RECEIVER_FOREGROUND` 0x10000000）。

### 3.4 核心断链：Greezer 广播缓存拒投
- 【事实】logcat 反复出现：
  ```
  BroadcastQueue: Greezer Denial: sending Intent { act=top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK flg=0x10000010 xflg=0x4 },
    from android (uid=1000) due to receiver ProcessRecord{447f1bf 9361:top.mlyr.subscreencenter/u0a384} (uid 10384) need cached broadcast
  ```
  以及 shell 发送（uid=2000）时相同的 "Greezer Denial ... need cached broadcast"。
- 【事实】**即使带 `FLAG_RECEIVER_FOREGROUND`、即使发送方是 system(1000) 或 shell(2000)，广播仍被判为需缓存**（多次复现）。
- 【事实】App 侧无任何收到 `EVENT_USER_DOUBLE_CLICK` 后的处理日志（无 RDSM / STATE_SYNC / 状态转移）。

### 3.5 主屏点亮 → Greeze THAW → 双击恢复
- 【事实】`cmd battery set ac 1` 触发 `PowerManagerService: Waking up from Dozing ... WAKE_REASON_PLUGGED_IN`，主屏 (groupId=0) 点亮。
- 【事实】随后 system_server 日志：
  ```
  PolicyMaker: HasForegroundService pkgName=top.mlyr.subscreencenter uid:10384
  ActionExecute: thaw uid = 10384 reason=screen on
  GreezeManager: THAW uid = 10384 pid = [ 9361 ] reason : screen on caller : 1
  ExternalInterface: setUidState, uid = 10384 allow = true
  GreezeManager: Uid 10384 was show on screen, skip it
  PolicyMaker: uid =10384 pkg=top.mlyr.subscreencenter reason=VISIBLE_APP
  ```
- 【事实】用户实机观察：THAW 发生后双击立即恢复，像素时钟 ServicePage 上屏；主屏再次熄灭后双击再次失效。

### 3.6 App 进程状态（检查时刻）
- 【事实】`ps -A` 显示 `9361 ... S< top.mlyr.subscreencenter`（存活，状态 S）。
- 【事实】`/proc/9361/cgroup`：`3:cpuset:/foreground`、`2:cpu:/foreground`、无 `freezer` 行。
- 【事实】`dumpsys activity processes`：`state: cur=FGS set=FGS`、`oom: curRaw=200 setRaw=200`、`isFrozen=false`、`isPendingFreeze=false`、`isFreezeExempt=false`、`mHasForegroundServices=true`。
- 【事实】主线程 `/proc/9361/task/9361/stat` 两次采样（间隔 3s）`utime=99, stime=22` 完全不变 —— 采样窗口内主线程未消耗 CPU。
- ⚠️ **注意（时效性）**：以上进程状态采样发生在第一次 `cmd battery set ac 1`（约 21:15:00，已唤醒主屏并可能已 THAW）之后。THAW 日志出现于 21:16:29。因此"未冻结"读数不能否定此前曾处于 Greeze 冻结态。

### 3.7 附带症状（同样有实证）
- 【事实】`dumpsys input`：`1150: channelName='a646fb8 top.mlyr.subscreencenter' responsive=false`，WaitQueue 积压 `MotionEvent(DOWN) age=74347ms`、`MotionEvent(UP) age=74122ms`；`Reason: a646fb8 ... not responding. Waited 5000ms for MotionEvent(action=DOWN)`。
- 【事实】`dumpsys activity lastanr`：`Input dispatching timed out (a646fb8 top.mlyr.subscreencenter ...)`，时间与输入 dump 一致。
- 【事实】`dumpsys window`：`mCurrentFocus / mObscuringWindow / mLastWakeLockObscuringWindow` 均指向 `a646fb8`；display 1 上下文 `isKeyguardShowing=true`。
- 【事实】`dumpsys display`：Display #1 `state OFF, committedState ON`。
- 【事实】`dumpsys power`：全局 `mWakefulness=Dozing`，PowerGroup 1 `wakefulness=3(DOZING)`，存在 sleep token `"Display-off" (display 1, 138249ms ago)` 与 `"keyguard" (display 0)`。

---

## 4. 关键发现解读

### 4.1 "Greezer Denial: need cached broadcast" 的含义
- 【事实】日志明文指出接收方（uid 10384）"need cached broadcast"。
- 【事实】与 `develop_broadcast_fix.md` 中记录的 MIUI 私有广播管线术语一致：
  - `BroadcastQueueModernStubImpl.checkReceiverIfRestricted()` → `GreezeManagerInternal.isRestrictReceiver()`
  - `isNeedCachedBroadcast()`（GreezeManager 内）
- 【推断】`FLAG_RECEIVER_FOREGROUND` 只优化 BroadcastQueue 的排队优先级（解决 505ms 延迟），**不越过** Greeze 层的"缓存判据"（本次为直接证据：带该 flag 仍被拒投）。

### 4.2 为什么"双击能唤醒屏幕却无内容"
- 【事实】硬件唤醒（KEY_WAKEUP → SurfaceFlinger On）与 Hook relay 均正常。
- 【推断】由于 relay 广播被缓存，App 收不到事件，状态机不执行 `OFF → SERVICE_ONLY`，`screenOn()/showService()` 不触发。系统自己把屏幕点亮后又因双击的第二阶段（`MiuiSubscreenDoubleTapGesture` → `goToSleep`）在 `cachedState=="OFF"` 时不被 Hook 拦截而再次熄灭，用户看到"闪亮一下即黑"或"始终不亮"。

---

## 5. 被排除的假设

| 假设 | 排除依据 |
|---|---|
| App 进程被杀 | 【事实】pid 9361 存活，FGS，adj=200 |
| App 处于 cgroup freezer 冻结 | 【事实】采样时无 freezer 行、`isFrozen=false`（注意采样时点偏差，见 3.6 警告） |
| 状态机 / `cachedState` 失步 | 【推断】sleep 未被拦截 → `cachedState=="OFF"` 正确；App 侧广播双向（App→Hook 的 STATE_SYNC 生效） |
| 硬件触控失效（无窗口→触控 HAL 关闭） | 【事实】getevent 出事件、KEY_WAKEUP 产生、SurfaceFlinger 点亮 |
| Keyguard 拒绝背屏唤醒 | 【事实】硬件唤醒链全部执行（PowerGroup Waking up / SF On） |
| Presentation 窗口 ANR 为根因 | 【推断】ANR 是冻结的**症状**（冻结进程无法 ack 输入）；且广播缓存独立于 ANR 反复出现 |
| 亮度轮询为病因 | 【事实】轮询已在未提交改动中移除，问题依旧（用户确认） |

---

## 6. 有效推断（明确标注，未经完全隔离验证）

1. **【推断】Greeze 冻结是根因机制**：主屏灭后约 10s，MIUI 将本模块 UID 判为"广播需缓存 + 输入挂起"（`need cached broadcast`、输入 ANR 均为其表现）。触发时间与用户观测的"约 10s"吻合，主屏点亮即 THAW、双击恢复（用户实机证实）。
2. **【推断】为何"充电动画能播"**：插电 → `WAKE_REASON_PLUGGED_IN` 唤醒**主屏** → Greeze THAW → 电池广播（及排队中的双击广播）放行 → Overlay 播放。充电能播正是因为把主屏带亮了；双击只亮背屏，不触发 THAW。
3. **【推断】`committedState=ON` / `state=OFF` 不一致**：冻结进程无法完成熄屏过渡渲染/状态回写，显示状态滞留。属症状而非病因。
4. **【推断】现有防线对 Greeze 无效**：FGS、`setCurProcState=4`、`setCurAdj=200`、ProcessPolicy 白名单（-100）、`Binder.linkToDeath`、`FLAG_RECEIVER_FOREGROUND` 均不构成 Greeze 冻结/广播缓存的豁免（第 9 节展开）。
5. **【推断】Greeze 判定不依赖 cgroup freezer**：进程未进 freezer cgroup 仍被"need cached broadcast"限制；Greeze 可能走独立标记/策略（PolicyMaker / GreezeManager），具体判据需查 miui-services 反编译源码确认（见第 10 节与后续智能体研究报告）。

---

## 7. 结论：根因链路（经实机验证）

```
主屏锁屏/息屏 ~10s
  → MIUI GreezeManager 将 top.mlyr.subscreencenter (uid 10384) 判为受限
      → ① 所有指向该 UID 的广播被缓存（"Greezer Denial: need cached broadcast"）★核心断链
      → ② 指向其窗口的输入事件不被 ack（Presentation 输入通道 ANR，WaitQueue 积压）
  → 用户双击背屏：
      → 硬件 KEY_WAKEUP 正常 → PowerGroup 唤醒 → SurfaceFlinger On（屏幕闪亮）
      → MiuiSubscreenDoubleTapGesture 识别 → goToSleep(1,6)
      → SubscreenHook relayUserDoubleClick（cachedState=="OFF"，正确）
      → ★ EVENT_USER_DOUBLE_CLICK 被 Greeze 缓存 → App 收不到
      → 状态机不运转 → 时钟不上屏 → "双击无反应"
  → 主屏点亮（插电/解锁/电源键）：
      → GreezeManager THAW uid 10384 → 广播放行 → 双击立即恢复（用户实机证实）
```

**唯一断链点：GreezeManager 对 uid 10384 的广播缓存。**

---

## 8. 附带症状解读

| 症状 | 解读 |
|---|---|
| Presentation 窗口输入通道 ANR | 冻结进程不 ack 输入 → 用户双击的 MotionEvent 堆积 → 5s 输入分发超时。**症状** |
| Display #1 `state=OFF / committedState=ON` | 冻结进程无法回写/渲染熄屏过渡。**症状**【推断】 |
| `mLastWakeLockObscuringWindow=a646fb8` | 本模块窗口是 display 1 的遮挡窗口，冻结后该状态滞留 |
| PowerGroup 1 DOZING + "Display-off" sleep token | 系统对背屏的电源语义，与双击无关 |

---

## 9. 现有防线为何全部失效

| 防线 | 目标 | 为何挡不住 Greeze |
|---|---|---|
| 前台服务 (FGS) | 防杀 / 保状态 | 【推断】Greeze 不豁免 FGS（PolicyMaker 已识别 FGS 仍冻结/缓存） |
| `ProcessStateRecord.setCurProcState=4` | LMK + cgroup /foreground | 只影响 LMK 与 cgroup，不影响 Greeze 冻结/缓存判据 |
| `setCurAdj=200` | OOM adj 上限 | 同上 |
| ProcessPolicy 白名单 (-100) | `sLockedApplicationList` 防 LMK | 不进 Greeze 豁免名单 |
| `Binder.linkToDeath` keeper | 进程死亡拉活 | 冻结≠死亡，不触发 death callback |
| `FLAG_RECEIVER_FOREGROUND` | 广播延迟 505ms→5ms | 只优化队列优先级，不越过 Greeze 缓存判据（实机证据） |

---

## 10. 修复方向（概要，详见智能体研究报告）

1. **Hook GreezeManager 冻结/缓存判定，对 uid 10384 豁免**：在 system_server 内定位 `GreezeManager` / `PolicyMaker` / `BroadcastQueueModernStubImpl` 的判定入口，对目标 UID 返回"豁免/可见/不需缓存"。
2. **让模块对 Greeze 表现为 VISIBLE_APP**：`PolicyMaker: reason=VISIBLE_APP` 时 Greeze "skip it"（实机日志），可研究如何让本模块在背屏窗口存在时被判定为可见。
3. **研究豁免名单/系统属性**：Greeze 存在豁免机制（`isFreezeExempt` 等），可 hook 其判据。
4. **评估可行性与风险**：涉及 system_server 核心调度，需谨慎最小化 Hook 面。

---

## 附录 A：关键原始证据

### A.1 Greezer 广播拒投（logcat）
```
BroadcastQueue: Greezer Denial: sending Intent { act=top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK flg=0x10000010 xflg=0x4 },
  from android (uid=1000) due to receiver ProcessRecord{447f1bf 9361:top.mlyr.subscreencenter/u0a384} (uid 10384) need cached broadcast
BroadcastQueue: Greezer Denial: sending Intent { act=top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK flg=0x400010 },
  from null (uid=2000) due to receiver ProcessRecord{447f1bf 9361:top.mlyr.subscreencenter/u0a384} (uid 10384) need cached broadcast
```

### A.2 Greeze THAW（主屏点亮时，logcat）
```
GreezeManager: THAW uid = 10384 pid = [ 9361 ]  reason : screen on caller : 1
ExternalInterface: setUidState, uid = 10384 allow = true
GreezeManager: Uid 10384 was show on screen, skip it
PolicyMaker: uid =10384 pkg=top.mlyr.subscreencenter reason=VISIBLE_APP
```

### A.3 硬件唤醒链（logcat）
```
MiuiInputKeyEventLog: keyCode:224 down:true eventTime:713329 ... isScreenOn:false keyguardActive:true
PowerGroup: Waking up power group from Asleep (groupId=1, uid=1000, reason=WAKE_REASON_WAKE_KEY, details=android.policy:KEY)...
SurfaceFlinger: Finished setting power mode On(2) on physical display 4630946949513469332
MiuiSubscreenDoubleTapGesture: subscreen double tap
PowerManagerService: goToSleepInternal[groupId =1] ... reason: sleep_button
```

### A.4 Presentation 窗口 ANR（dumpsys input / activity lastanr）
```
1150: channelName='a646fb8 top.mlyr.subscreencenter' ... responsive=false
  WaitQueue: length=4
    MotionEvent(action=DOWN) age=74347ms
    MotionEvent(action=UP)   age=74122ms
Reason: a646fb8 top.mlyr.subscreencenter is not responding. Waited 5000ms for MotionEvent(action=DOWN)
ANR time: 21:06:16  Reason: Input dispatching timed out (a646fb8 ...)
```

### A.5 进程状态（dumpsys activity processes，采样时点见 3.6 警告）
```
state: cur=FGS  set=FGS
oom:  curRaw=200 setRaw=200
isFrozen=false isPendingFreeze=false isFreezeExempt=false
cgroup: 3:cpuset:/foreground  2:cpu:/foreground  （无 freezer 行）
```

### A.6 getevent（/dev/input/event7，双击时）
```
0001 014a 00000001   BTN_TOUCH DOWN
0003 0039 00000081   ABS_MT_TRACKING_ID
0003 0035 0000af00   ABS_MT_POSITION_X (44800)
0003 0036 0000c60c   ABS_MT_POSITION_Y (50700)
0003 0039 ffffffff   释放
0001 014a 1          BTN_TOUCH DOWN（第二次点击，150ms 后）
```

---

## 附录 B：本会话使用的诊断命令

| 命令 | 用途 |
|---|---|
| `adb shell dumpsys display \| grep -A30 mDisplayId=1` | Display #1 电源/状态 |
| `adb shell dumpsys power \| grep -E "groupId|wakefulness"` | PowerGroup 状态 |
| `adb shell dumpsys input` | 输入设备 / 窗口通道 / ANR / WaitQueue |
| `adb shell dumpsys activity lastanr` | 最近 ANR 原因 |
| `adb shell dumpsys activity processes` | 进程 state/oom/frozen 标志 |
| `adb shell cat /proc/<pid>/cgroup` | cgroup（freezer 检查） |
| `adb shell cat /proc/<pid>/task/<tid>/stat` | 主线程 CPU 增量 |
| `adb shell getevent -pl` / `getevent -t /dev/input/event7` | 触控设备能力 / 双击原始事件 |
| `adb shell logcat -c; logcat -d \| grep ...` | 抓取唤醒/Hook/Greezer 日志 |
| `adb shell am broadcast -a top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK` | 广播投递测试 |
| `adb shell cmd battery set ac 1` / `cmd battery reset` | 模拟充电（触发主屏唤醒） |

---

*报告完。核心结论：双击失效根因是 GreezeManager 对 uid 10384 的广播缓存，非硬件、非 Hook、非 App 进程死亡。*
