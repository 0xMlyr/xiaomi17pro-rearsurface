# 背屏双击广播延迟 — 探索、根因与解决方案

## 一、问题现象

App 进入后台后，双击背屏的响应速度稳定地比前台运行时慢约 500ms。该延迟发生在 system_server 的 Hook 通过广播通知 App 进程的环节。

### 量化数据

通过精确时间戳测量（system_server 发送时刻 vs App 接收时刻）：

| 版本 | relayDelay |
|---|---|
| 无任何优化（v7 初始） | **505ms** |
| + procState=4 | 504ms |
| + procState=4 + setProcState=4 | 503ms |
| + procState=4 + setProcState=4 + adj=200 | 502ms |
| **+ FLAG_RECEIVER_FOREGROUND** | **5ms** |

延迟从 505ms 降至 5ms——**降低 100 倍**。

## 二、探索过程

### 2.1 第一个方向：Standby Bucket

App 在后台时 standby bucket 为 10（RESTRICTED）或 40（主屏息屏后）。尝试通过 `adb shell am set-standby-bucket active` 手动改为 ACTIVE，但效果不持久——MIUI 会重新评估。

**结论**：Standby bucket 下调是**伴随现象**而非根因——它和广播延迟由同一个上游原因（MIUI 后台进程管理）触发，但两者之间无直接因果。

### 2.2 第二个方向：MIUI 进程锁（ProcessPolicy）

复刻 REAREye 的 `updateApplicationLockedState(package, -100, true)`，通过 Hook `ProcessPolicy.systemReady()` 在开机时将 App 进程锁定在 OOM adj -100。

**结果**：进程不会被杀，但广播延迟未改善。

**根因**：`updateApplicationLockedState` 操作的是 `sLockedApplicationList`——这是 MIUI 的防杀白名单，阻止 LMK/ProcessKiller 回收进程。它不影响 `procState`，也不影响广播队列的投递分类。锁的是 OOM 生死，不是广播节流。

### 2.3 第三个方向：procState 干预（ProcessStateRecord）

`ProcessRecord.mProcState` 是 Android 的原生进程状态机，决定：
- 进程在哪个 cgroup
- OOM adj 计算方法
- **广播被分配到前台队列还是后台队列**

通过 Hook `ProcessStateRecord.setCurProcState(int)` 将 `mCurProcState` 强制保持在 4（`PROCESS_STATE_FOREGROUND_SERVICE`）。同时 Hook `ProcessStateRecord.setCurAdj(int)` 将 adj 上限设为 200（`PERCEPTIBLE_APP_ADJ`）。

Hook 生效后验证所有指标：

```
curProcState = 4  ✓
cgroup cpu    = /foreground  ✓
cgroup cpuset = /foreground  ✓
isFrozen      = false  ✓
standby bucket = 10 (ACTIVE)  ✓
```

**结果**：延迟依旧是 ~503ms。

**根因**：`ProcessStateRecord` 维护两个 state 字段：

| 字段 | setter | 消费者 |
|---|---|---|
| `mCurProcState` | `setCurProcState(int)` | LMKD、cgroup |
| `mSetProcState` | `setSetProcState(int)` | **BroadcastQueue 分类** |

我们只 Hook 了 `setCurProcState`。`mCurProcState=4` 正确优化了 LMKD 和 cgroup，但 `BroadcastQueue.enqueueBroadcastLocked()` 读取的是 `mSetProcState`——而这个字段仍然被 MIUI 降级为后台值，所以广播依然进入**后台队列**，享受批量延迟投递。

补加 `setSetProcState` Hook 后，情况不变——`mSetProcState` 也成功设为 4，但延迟依然 ~502ms。这说明 MIUI **不依赖 `mSetProcState` 做广播分类**，而是用了自定义逻辑。

### 2.4 第四个方向：MIUI 私有广播管线

反编译 `miui-services.jar` 发现 `BroadcastQueueModernStubImpl.java`（984 行），MIUI 在 AOSP BroadcastQueue 之上叠加了完整的私有调度层，包含：

- `checkReceiverAppDealBroadcast()` — 广播权限/安全校验
- `checkReceiverIfRestricted()` — 调用 `GreezeManagerInternal.isRestrictReceiver()` 限制接收
- `checkApplicationAutoStart()` — 控制广播拉活
- `isNeedCachedBroadcast()` — 冻结 UID 的广播缓存（GreezeManager 内）
- `deferBroadcastForMiui()` — 特定广播的延迟调度

所有过程指标均最优但延迟依旧——广播在进入 App 进程之前已在 AMS 调度队列中排队。**MIUI 对非前台广播的投递做了强制批处理，阈值约 500ms，不依赖 procState。**

### 2.5 真正的解法

**`Intent.FLAG_RECEIVER_FOREGROUND`**。

AOSP 文档标注为"内部使用（不应由应用设置）"，但它在 `BroadcastQueue.enqueueBroadcastLocked` 中的语义是精确的：

```
intent.flags & FLAG_RECEIVER_FOREGROUND
  → 所有 receiver 按 FOREGROUND 优先级调度
  → 跳过后台批处理队列
  → 立即投递
```

设置此 flag 后，广播直接从 505ms 降为 5ms——最后的 5ms 是无法消除的进程间 RPC 延迟。

## 三、最终架构

### 延迟优化三层

| 层 | 机制 | 目的 |
|---|---|---|
| `cachedState` mirror | `STATE_SYNC` 广播同步状态到 Hook | 双击瞬间决策（拦截/放行）零延迟 |
| `FLAG_RECEIVER_FOREGROUND` | intent flag | 广播 relay 投递从 505ms 降为 5ms |
| procState/adj guard | ProcessStateRecord Hook | LMKD 不杀、cgroup 保持前台 |

### 不走 procState 决议层的原因

即使 `mSetProcState=4`，MIUI 仍将广播放入后台批处理。`FLAG_RECEIVER_FOREGROUND` 在更底层（intent 本身）覆盖了这一决策。它绕过了 MIUI 对进程状态的重新评估，直接告诉 `BroadcastQueue`：**"此条广播按前台投递"**。

### Hook 清单（SubscreenHook.java 当前所有 Hook 点）

| 目标类 | Hook 方法 | 类型 | 职责 |
|---|---|---|---|
| WMS Stub impl | `addWindowBegin` | before | TYPE_PRESENTATION 窗口放行 |
| WMS Stub impl | `hasPermission` | before | Display#1 权限授权 |
| PMS | `handleDualScreenCoverEvent` | after | PMS 实例捕获 |
| PMS$BinderService | `goToSleepWithDisplayId` | before | 双击 SLEEP 拦截/放行 |
| PMS$BinderService | `wakeUpWithDisplayId` | before | 双击 WAKE relay |
| ProcessPolicy | `systemReady` | after | 进程锁定（防杀） |
| ProcessStateRecord | `setCurProcState` | before | procState 强制=4 |
| ProcessStateRecord | `setSetProcState` | before | setProcState 强制=4 |
| ProcessStateRecord | `setCurAdj` | before | adj cap=200 |

### 广播清单

| 广播 Action | 方向 | 用途 |
|---|---|---|
| `EVENT_USER_DOUBLE_CLICK` | Hook → App | relay 双击事件（带 FLAG_RECEIVER_FOREGROUND） |
| `STATE_SYNC` | App → Hook | 同步状态机状态到 Hook 缓存 |
| `WAKE` / `SLEEP` | App → Hook | 电源控制（reason=5，不被拦截） |
| `BRIGHTNESS` / `AUTO_BRIGHTNESS` / `GET_BRIGHTNESS` | App → Hook | 背屏亮度控制 |
| `REGISTER_KEEPER` | App → Hook | Binder 死亡回调保活 |

## 四、关键教训

1. **MIUI 的广播调度不依赖标准 procState 分类**。即使 `setCurProcState` 和 `setSetProcState` 都设为前台，MIUI 仍走自定义排队逻辑。

2. **`FLAG_RECEIVER_FOREGROUND` 是唯一能在 intent 层面覆盖 MIUI 决策的机制**。它不依赖进程状态，直接告诉 BroadcastQueue 按前台处理此条广播。

3. **逐层验证比猜测有效**。procState → setProcState → FLAG 的渐进式排查，每一步都有量化数据确认否定了上一个假设。最终在 AOSP Intent API 层找到了正确答案。

---

*本文档记录了 v7 架构下广播延迟问题的完整探索过程。涉及的反编译源码路径：`Decompile File/miui-services-decompiled/sources/com/android/server/am/`*
