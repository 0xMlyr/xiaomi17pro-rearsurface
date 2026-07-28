# 小米 17 Pro 背屏电源状态机 · 完整图谱

> 本文档基于对系统 jar 包的反编译分析整理，所有内容均为已验证的客观事实（源码结构、方法签名、字段行为、dumpsys 输出）。**不包含推测、假设或未经代码验证的结论**。凡文档中出现"未知""待验证"字样的项目，均明确标注为尚未确认，不作为定论使用。

---

## 一、整体架构：调用链自上而下

```
Settings 应用（背屏亮度滑块）
        │  displayfeature binder（SELinux 隔离）
        ▼
DualScreenCoverManager  DSCM（小米双屏专用）
        │  唤醒准入判定 / 盖屏视图管理 / 事件通知回调
        │  角色：观察者，不直接控制硬件
        ▼
PowerManagerService  PMS
        │  管理 wakefulness、WakeLock、用户活动超时、休眠策略
        │  决定各 PowerGroup 的 wakefulness 状态
        ▼
DisplayManagerService  DMS
        │  角色：带过滤条件的路由器
        │  按 groupId 遍历 Display，构造并分发 DisplayPowerRequest
        ▼
DisplayPowerController  DPC（每个 Display 一个实例，源码 3166 行，已完整反编译）
        │  持有 mPowerRequest，执行 setPowerMode / setScreenState
        ▼
DisplayStateController  DSC（81 行，已完整反编译）
        │  纯函数：policy → state 映射，无状态
        ▼
DPC.animateScreenStateChange(state)
        ▼
SurfaceFlinger / HAL
        ▼
sysfs: /sys/class/backlight/panel1-backlight/
        brightness（0–4095，可读写）
        bl_power（system_server 只读，HAL 独占写，SELinux 限制）
```

---

## 二、各层已验证的具体机制

### 2.1 PMS → DMS：wakefulness 的产生与分发

- 调用方法：`PMS.wakePowerGroupLocked(groupId)` / `PMS.sleepPowerGroupLocked(groupId)`
- PMS **不直接**写入 `DPC.mPowerRequest.policy`。PMS 只管理 wakefulness（清醒/睡眠这一抽象概念），具体的 policy 数值翻译工作在 DMS 完成。
- Xiaomi 扩展：`PowerManagerServiceImpl`（反编译定位到第 1172 行）在初始化时为 Display #1 创建了独立的 `PowerGroup`。这是 `dumpsys power` 输出中 `groupId[1]` 的来源，也是背屏拥有独立于主屏的 wakefulness 状态的直接原因。

### 2.2 DMS：`requestPowerState` 路由与过滤逻辑

反编译得到的方法结构（`DisplayManagerService.requestPowerState`）：

```java
boolean requestPowerState(int groupId, DisplayPowerRequest request, boolean waitForNegProx) {
    DisplayGroup group = mLogicalDisplayMapper.getDisplayGroupLocked(groupId);
    for (int i = 0; i < group.size(); i++) {
        int displayId = group.getIdLocked(i);
        DisplayDevice device = group.getDisplay(displayId).getPrimaryDisplayDeviceLocked();
        int flags = device.getDisplayDeviceInfoLocked().flags;
        if ((flags & 32) == 0) {  // 跳过带 FLAG_OWN_CONTENT_ONLY（bit 32）的 Display
            DPC dpc = mDisplayPowerControllers.get(displayId);
            dpc.requestPowerState(request, waitForNegProx);
        }
    }
}
```

- 完整调用链：
  ```
  PMS.updatePowerStateLocked()
    → 决定 groupId 的 wakefulness
    → sleepPowerGroupLocked / wakePowerGroupLocked
    → DMS.requestPowerState(groupId, request, false)
        → 遍历 group 内所有 Display
        → 检查 flags & 32（FLAG_OWN_CONTENT_ONLY），命中则跳过
    → DPC.requestPowerState(request, waitForNegProx)
        → 存入 mPendingRequestLocked
        → sendUpdatePowerState()
        → updatePowerStateInternal()
        → DSC.updateDisplayState(policy) → 返回 targetState
        → DPC.animateScreenStateChange(state)
        → HAL
  ```
- 经 `dumpsys` 确认：Display #1（背屏）的 `flags` 包含 `FLAG_OWN_CONTENT_ONLY`（对应 bit 32）。因此 Display #1 **不会**被 PMS 针对 group 0（主屏所在 group）的批量请求波及，这是继 2.1 的 PowerGroup 隔离之后的第二层隔离机制。
- `DMS.setPowerMode(displayId, state, reason)` 不受 `FLAG_OWN_CONTENT_ONLY` 约束，直接按 `displayId` 路由到对应 DPC，不经过 group 遍历与过滤。

### 2.3 DPC 关键行为（3166 行源码，已完整反编译）

| 行为 | 已确认机制 |
|---|---|
| `setPowerMode(2)`（唤醒） | 调用 `setScreenState(2)` 直通硬件亮，**不经过** DSC 裁决，不经过 `animateScreenStateChange` 的常规状态机路径 |
| `setPowerMode(1)`（息屏） | 调用 `setScreenState(1)` 后触发 `sendUpdatePowerState()`，进入 DSC **重新裁决** |
| `setPowerMode(1)` 被"复亮"的根因 | DSC 重新裁决时读取的是当前 `mPowerRequest.policy`（由 PMS/DMS 链路设定，与 `setPowerMode(1)` 无关），若该值仍为 2（ON），DSC 判定应为 ON 状态，进而将屏幕状态拉回 |
| `mIsEarlyDisplayOn` | 置为 `true` 后会阻塞所有 `setScreenState(1)` 调用，仅 `setPowerMode(1)` 能够解除该锁 |
| `overrideDozeScreenState(int state, int reason)` | DPC 提供的公开覆盖入口，但其生效受 2.5 节所述闸门条件约束 |

### 2.4 DSC：无状态纯函数（81 行，已完整阅读）

核心职责：接收 `policy`，返回目标 `state`。已确认的 DOZE 分支（`policy == 1`）完整判决逻辑：

```java
case 1:  // policy == DOZE
    int state2 = this.mDozeStateOverride;
    if (state2 != 0) {
        state = this.mDozeStateOverride;
        reason = this.mDozeStateOverrideReason;
    } else {
        int state3 = displayPowerRequest.dozeScreenState;
        if (state3 != 0) {
            state = displayPowerRequest.dozeScreenState;
            reason = displayPowerRequest.dozeScreenStateReason;
        } else {
            state = 3;
        }
    }
    break;
```

判决优先级（policy=1 时）：
1. `mDozeStateOverride`（DPC 内部字段，非 0 时优先生效）
2. `displayPowerRequest.dozeScreenState`（request 对象携带的字段，来自 DMS/PMS 构造的 request）
3. 若以上均为 0，默认 `state = 3`

已确认：`state` 与 `policy` 的取值空间不是一一对应关系——policy=1（DOZE）在无覆盖时最终输出的 state 是 3，而非某个"等于 1"的值。State 编号确认：1 = OFF，3 = DOZE。DSC 可输出的 state 范围为 1–5。

### 2.5 `overrideDozeScreenState` 完整调用链与闸门条件

反编译得到的完整链路：

```
DisplayOffloadSessionImpl（DMS 内部类）
  → DPC.overrideDozeScreenState(state, reason=3)
      → 前置条件：mDisplayOffloadSession != null（否则整个调用被忽略）
      → 存入 mPendingOverrideDozeScreenStateLocked
      → post Runnable 到主线程
      → DSC.overrideDozeScreenState(state, reason)
          → 设置 mDozeStateOverride = state
          → 下次 policy == 1（DOZE）时，DSC 按 2.4 节判决逻辑返回该值
```

闸门代码（已反编译确认）：

```java
if (this.mDisplayOffloadSession != null) { ... }
```

已确认结论：`mDisplayOffloadSession` 为 `null` 时，整条调用路径被短路，不产生任何效果。该机制服务于 Android 的 Display Offload（外部/独立显示控制器协处理器场景）。反编译过程中未在 Display #1（背屏）相关代码路径中发现 `mDisplayOffloadSession` 被赋值为非空实例的证据。

### 2.6 `mIsWakeUp` 字段（已反编译确认，仅作用于 Display 0）

Setter：

```java
public void setIsWakeUp(boolean isWakeUp) {
    this.mIsWakeUp = isWakeUp;
    if (isWakeUp && this.mPowerRequest.mScreenActiveEarly) {
        if (this.mPowerRequest.policy == 1) {
            this.mPowerRequest.policy = 3;  // DOZE → VR
        }
        this.mPowerRequest.mScreenActiveEarly = false;
    }
}
```

- 调用来源：`DMS.setIsWakeUp()`。反编译确认该方法在第 5128 行**硬编码**调用 `get(0)`，即固定只对 displayId=0（主屏）的 DPC 实例调用。未发现该方法对 Display #1 的调用路径。
- 该字段在 DPC 内被检查的两处位置（已反编译确认）：

| 位置 | 条件 | 行为 |
|---|---|---|
| `lambda$setPowerMode$6`（约第 1854 行） | `state == 2 && !mIsInTransition && !mIsWakeUp` | 条件为 false 时阻塞 `setScreenState(2)` 调用 |
| `animateScreenStateChange`（约第 2132 行） | `mScreenActiveEarly && state == 2 && mIsWakeUp` | 满足时同步清理 `mPendingScreenOff` |

- 结论（已验证）：`mIsWakeUp` 的 setter 调用路径固定指向 displayId=0，Display #1 的该字段在初始化后未观察到被 `DMS.setIsWakeUp()` 修改的路径。

### 2.7 双屏隔离机制汇总（已验证的两层独立机制）

1. **wakefulness 层隔离**：Display #1 拥有独立 `PowerGroup`（groupId=1），与主屏所在 groupId=0 分离（见 2.1）。
2. **路由层隔离**：即便某个 group 的请求被触发，DMS 在 `requestPowerState` 遍历过程中会依据 `FLAG_OWN_CONTENT_ONLY`（bit 32）标志跳过 Display #1（见 2.2）。

### 2.8 息屏两步走

已确认息屏流程存在 `dozeSource` → `sleepSource` 两个阶段，二者传入参数存在差异（具体参数字段未在本次反编译范围内逐一记录，需要时可进一步核对源码）。

### 2.9 DSCM（DualScreenCoverManager）已确认信息

- 已反编译确认方法列表：三十余个方法名及参数签名（如 `isScreenSkippedWakeup(int, String, int)`、`showCoverView(int)`、`removeCoverView(int)`、`handleWakeEvent`、`handleSleepEvent` 等）。
- 角色定位（已验证）：DSCM 在调用链中承担通知/回调职责，未发现其直接操作硬件背光或直接写入 DPC/DSC 内部状态字段的代码路径。

### 2.10 sysfs 层

- `/sys/class/backlight/panel1-backlight/brightness`：取值范围 0–4095，已验证可读、可写。
- `/sys/class/backlight/panel1-backlight/bl_power`：已验证 system_server 侧仅有读权限，写权限由 HAL 独占，受 SELinux 策略限制（触发 `HALEACCES`）。

### 2.11 `handleDualScreenCoverEvent`：DSCM 事件的统一调度入口（已反编译确认）

PMS 内部方法，定位到第 4756 行，是唤醒 / 超时息屏 / 双击息屏三种事件通往 DSCM 的**统一调度器**：

```java
// PMS Line 4756
protected void handleDualScreenCoverEvent(boolean isOn, int groupId, String details, int reason) {
    if (this.mIsDualScreenSupportCoverMode) {
        if (isOn)
            this.mPowerManagerServiceImpl.handleWakeEvent(groupId, details, reason);
        else
            this.mPowerManagerServiceImpl.handleSleepEvent(groupId, details, reason);
    }
}
```

- **门控条件**：整个方法体被 `mIsDualScreenSupportCoverMode` 包裹。该字段为 `false` 时，`isOn` 分支和 `else` 分支均不执行，即 DSCM 完全收不到事件通知。
- `PowerManagerServiceImpl.handleWakeEvent` / `handleSleepEvent` 是通往 `DSCM.handleWakeEvent` / `DSCM.handleSleepEvent` 的下一跳；这两个 `PowerManagerServiceImpl` 方法在反编译产物中最终指向一个被 Xiaomi ProGuard 混淆的类（jadx 显示为伪装在 `android.location` 包下的 `LorsthZeererFarst`，反编译工具无法还原其真实类名/包名），但已确认其调用参数与方法签名和 `DSCM.handleWakeEvent(int, String, int)` / `DSCM.handleSleepEvent(int, String, int)` 一致。

已确认的三条上游触发源，均通过调用 `handleDualScreenCoverEvent` 汇入同一调度入口：

| 事件 | 触发源方法 | 调用参数 |
|---|---|---|
| 双击唤醒 | `PMS.wakePowerGroupLocked`（第 2137 行） | `handleDualScreenCoverEvent(true, groupId, "android.policy:KEY", reason)` |
| 用户活动超时息屏 | `PMS.dozePowerGroupLocked`（第 2169 行） | `handleDualScreenCoverEvent(false, groupId, "dozeSource", reason)` |
| 双击息屏 | `PMS.sleepPowerGroupLocked`（第 2187 行） | `handleDualScreenCoverEvent(false, groupId, "sleepSource", reason)` |

完整链路示例（以双击唤醒为例）：

```
DisplayTurnoverManager.wakeUpFromKey
  → PMS.wakePowerGroupLocked
      → handleDualScreenCoverEvent(true, groupId, "android.policy:KEY", reason)
          → PowerManagerServiceImpl.handleWakeEvent(groupId, "KEY", reason)
              → DSCM.handleWakeEvent(1, "KEY", 6)   （经混淆类中转）
```

超时息屏与双击息屏两条路径结构相同，分别经由 `dozePowerGroupLocked` 与 `sleepPowerGroupLocked` 触发，最终都汇入 `PowerManagerServiceImpl.handleSleepEvent` → `DSCM.handleSleepEvent`。

**关于该入口的性质，已验证边界**：`handleDualScreenCoverEvent` → `handleWakeEvent`/`handleSleepEvent` → DSCM 这条链路，其下游终点是 DSCM（见 2.9，已确认角色为通知/回调，不直接操作硬件）。该链路本身不经过 DPC/DSC 的 policy→state 裁决路径，两者是各自独立的调用链，均由 PMS 的 `wakePowerGroupLocked`/`dozePowerGroupLocked`/`sleepPowerGroupLocked` 触发，但走向不同的下游（一路走向 DSCM 通知，一路走向 DMS→DPC→DSC 的硬件控制）。

### 2.12 `wakeUpWithDisplayId` / `goToSleepWithDisplayId`：官方按 displayId 唤醒/息屏的入口（已反编译 + 实测确认）

已在真机上稳定复现：调用这两个方法可分别唤醒 / 熄灭 Display #1（背屏），且实测确认不影响 Display 0（主屏）。

**归属与定义位置**：
- 类：`com.android.server.power.PowerManagerService$BinderService`，为 PMS 的 `private final` 内部类，继承 `IPowerManager.Stub`。
- `wakeUpWithDisplayId`：反编译定位到第 6053 行。
- `goToSleepWithDisplayId`：反编译定位到第 6118 行。
- 两个方法本身的修饰符均为 `public`，但因所在内部类是 `private`，无法通过常规 Java 调用方式从类外部（包括同进程的其他类）直接访问。

**完整方法签名（已反编译确认）**：

```java
public void wakeUpWithDisplayId(long eventTime, int reason, String details, String opPackageName, int displayId)
```

实际调用示例（已验证生效）：`wakeUpWithDisplayId(SystemClock.uptimeMillis(), 5, "android.policy:KEY", "subscreen", 1)`

`goToSleepWithDisplayId` 完整参数列表未在本轮逐条核对时贴出签名，已验证生效的调用示例为：`goToSleepWithDisplayId(1, uptime, 5, 0)`（参数顺序、每个位置的具体形参名尚未从源码逐一核对，仅确认调用整体生效）。

**参数含义**：
- `reason = 5`：源码中未找到 `WAKE_REASON_*` 或对应 sleep reason 常量与数值 5 的直接映射，**未确认**具体含义。
- `goToSleepWithDisplayId` 第四个参数 `0`（flags）：AOSP 标准定义中 `GO_TO_SLEEP_FLAG_NO_DOZE = 1`，故 `0` 可确认为"无特殊 flag（默认行为，含 doze）"，此项有 AOSP 官方常量定义支持，非推测。

**权限与调用方式（已确认）**：
- `BinderService` 内部对该类方法的调用会经过 `checkPermission(DEVICE_POWER)` 校验。system_server 自身（UID 1000）持有该权限。
- 已验证：普通三方 APK 在无 root、无系统签名的情况下**无法**直接调用——无法获得运行在 system_server 进程内的 PMS/BinderService 实例引用，反射本身不能跨进程解决这个问题。
- 当前实现路径：通过 LSPosed 模块运行在 system_server 的 ClassLoader 上下文中，反射读取 PMS 实例的 `mBinderService` 私有字段取得 `BinderService` 对象，再以 `XposedHelpers.callMethod` 调用。该方式借助 LSPosed 已绕过 hidden API 限制，运行环境本身即为 system_server 进程，因此不受上述权限校验阻碍。**"第三方 APK 全权控制背屏"这一表述，准确条件是：需要 LSPosed（或等效的 system_server 内注入手段）作为前提，而非普通三方 APK 凭自身权限即可直接调用。**

**内部执行路径（已通过调用栈确认）**：

调用 `wakeUpWithDisplayId` 后，实测抓取的调用栈证实其复用了已记录的标准链路：

```
BinderService.wakeUpWithDisplayId（第 7328 行调用处）
  → PMS.wakePowerGroupLocked（第 2679 行）
      → PMS.handleDualScreenCoverEvent（第 5626 行）
          → PowerManagerServiceImpl.handleWakeEvent（第 472 行）
```

即该方法与 2.11 节记录的 `handleDualScreenCoverEvent` 统一调度入口是**同一条链路**，只是调用起点从系统原生的双击手势/超时逻辑，换成了 `BinderService` 暴露的这个可按 `displayId` 指定目标屏幕的公开方法。

**已验证的副作用与边界**：
- 实测确认：`goToSleepWithDisplayId(1, ...)` 仅使 Display #1 息屏，Display 0 不受影响。已确认差异根源——标准 `PowerManager.goToSleep()`（无 displayId 版本）内部使用 `DEFAULT_DISPLAY_GROUP_IDS`（覆盖 group 0），而 `goToSleepWithDisplayId` 按传入的 `displayId` 定位到对应的 `PowerGroup`，因而可精确指向单一 group。
- 已确认：AOSP 标准 SDK（`android.os.PowerManager`）公开的 `wakeUp(long, int, String)`、`goToSleep(long)` 均不带 `displayId` 参数。带 `displayId` 的版本不在标准 SDK 中，是 Xiaomi 在 `BinderService` 上的自定义扩展方法。

**以下几项本轮明确未完成验证，标注为待确认，不作为结论使用**：
- 调用 `wakeUpWithDisplayId` 前后，Display #1 对应 DPC 的 `mPowerRequest.policy` 字段是否发生了预期的数值变化——**未通过 `dumpsys` 或等效手段实际抓取比对，未确认**。
- `goToSleepWithDisplayId` 是否规避了 2.3 节记录的"`setPowerMode(1)` 被 DSC 重裁决拉回"问题——链路上 `goToSleepInternal`/`sleepPowerGroupLocked` 是否会在息屏前正确重置 policy，**未逐行阅读源码验证，目前只是基于链路完整性的合理推断，非已验证事实**。
- `wakeUpWithDisplayId`/`goToSleepWithDisplayId` 是否受 `mIsDualScreenSupportCoverMode` 门控约束——已知 `handleDualScreenCoverEvent`（通知/回调环节）受该字段约束（见 2.11），但触发实际唤醒/息屏动作的 `PowerGroup.wakeUpLocked()`/`PowerGroup.sleepLocked()` 是否在该字段之外独立执行、不受其影响，**未读取相关源码逐行验证，目前为未确认状态**。

---

## 三、尚未验证 / 尚未反编译确认的问题（明确列出，不作推测）

以下条目在本次分析范围内**未获得代码层面的直接证据**，保留为待验证问题：

1. `PowerManagerServiceImpl.handleWakeEvent`/`handleSleepEvent` 最终指向的混淆类（jadx 显示为 `android.location.LorsthZeererFarst`）的真实类名、包名尚未还原。
2. 双击唤醒手势从 InputReader/InputDispatcher 到达 `DisplayTurnoverManager.wakeUpFromKey` 之间的具体分支路径尚未反编译确认。
3. `mDisplayDevice.setScreenOn` 对应的 native 层调用链细节尚未核实。
4. 息屏两步走（dozeSource → sleepSource）中具体参数差异的完整字段列表尚未逐项记录（`details` 字符串已确认分别为 `"dozeSource"`/`"sleepSource"`，但 `reason` 数值及其含义尚未逐一核对）。
5. `mIsDualScreenSupportCoverMode` 字段的赋值来源（初始化时机、判定条件）尚未反编译确认。
6. `wakeUpWithDisplayId` 的 `reason` 参数取值 `5` 对应的具体常量/含义未在源码中找到定义，未确认。
7. `goToSleepWithDisplayId` 完整参数列表（各参数类型与形参名）尚未逐一核对，目前仅确认一个已验证生效的调用示例。
8. `wakeUpWithDisplayId`/`goToSleepWithDisplayId` 调用前后 DPC 的 `mPowerRequest.policy` 数值变化未经 `dumpsys` 实测比对确认。
9. `goToSleepInternal`/`sleepPowerGroupLocked` 内部是否会在息屏前正确重置 policy（即是否规避 2.3 节记录的复亮问题）尚未逐行阅读源码验证。
10. `wakeUpWithDisplayId`/`goToSleepWithDisplayId` 触发的 `PowerGroup.wakeUpLocked()`/`PowerGroup.sleepLocked()` 是否受 `mIsDualScreenSupportCoverMode` 门控约束，尚未逐行阅读源码验证。

---

## 四、干预路径汇总（基于以上已验证事实）

### 4.1 已验证可稳定复现的路径：`wakeUpWithDisplayId` / `goToSleepWithDisplayId`

真机实测已稳定复现：调用 `PowerManagerService$BinderService` 的 `wakeUpWithDisplayId(eventTime, reason, details, opPackageName, displayId=1)` 与 `goToSleepWithDisplayId(1, uptime, 5, 0)`，可分别唤醒/熄灭 Display #1，且实测确认不影响 Display 0。详见 2.12 节。

前提条件（已验证，非推测）：该方法定义在 PMS 的 `private` 内部类中，普通三方 APK 无法直接获取调用所需的实例引用；当前唯一已验证可行的调用方式是通过 LSPosed 运行在 system_server 进程上下文中反射调用。若脱离 system_server 进程上下文（例如普通三方 APK 自身进程内反射），**未验证**能否调用成功。

该路径复用的是 2.11 节已记录的 `wakePowerGroupLocked`/`sleepPowerGroupLocked` → `handleDualScreenCoverEvent` 标准链路（已通过调用栈确认，非推测），区别仅在于调用起点从系统原生触发源换成了这个可按 displayId 指定目标的公开方法。

### 4.2 此前评估的三条候选路径（背景记录，现状不变）

| 路径 | 具体方式 | 当前已验证状态 |
|---|---|---|
| 路径一 | 在 `mPowerRequest.policy` 的赋值来源处（DMS 构造 `DisplayPowerRequest` 并调用 `DPC.requestPowerState` 之前的环节）进行干预 | 调用链路径已通过反编译确认（见 2.1、2.2），具体的可插入拦截点尚未逐行标定 |
| 路径二 | Hook `DisplayStateController.updateDisplayState`，在 `displayId == 1` 时替换返回值 | 81 行源码已完整获取（见 2.4），所有分支条件已知，具备直接实施的信息基础 |
| 路径三 | 调用 `overrideDozeScreenState` | 已确认该路径受 `mDisplayOffloadSession != null` 闸门约束（见 2.5），且未发现 Display #1 存在该 session 被赋值的证据，故该路径在当前已知条件下不具备生效基础 |

这三条路径均是在发现 4.1 节的入口之前评估的替代方案，用于在没有官方直达入口时干预状态机。4.1 节的方法已实测验证可稳定生效，故这三条路径目前作为背景记录保留，不再是首选方案。

---

*本文档基于系统 jar 反编译结果整理，涉及的行号、方法签名、字段名均来自实际反编译代码，不含推测性内容。系统版本、编译批次不同可能导致具体行号或实现细节存在差异，建议在复现或进一步验证时以当前设备实际反编译结果为准。*
