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

---

## 三、尚未验证 / 尚未反编译确认的问题（明确列出，不作推测）

以下条目在本次分析范围内**未获得代码层面的直接证据**，保留为待验证问题：

1. DSCM 的 `handleWakeEvent` / `handleSleepEvent` 的具体调用方（上游触发源，如是否来自 InputManager 或 Xiaomi 自定义组件）尚未反编译确认。
2. 双击唤醒手势从 InputReader/InputDispatcher 到达 DSCM 之间的具体分支路径尚未反编译确认。
3. `mDisplayDevice.setScreenOn` 对应的 native 层调用链细节尚未核实。
4. 息屏两步走（dozeSource → sleepSource）中具体参数差异的完整字段列表尚未逐项记录。

---

## 四、三条候选干预路径的最终状态（基于以上已验证事实）

| 路径 | 具体方式 | 当前已验证状态 |
|---|---|---|
| 路径一 | 在 `mPowerRequest.policy` 的赋值来源处（DMS 构造 `DisplayPowerRequest` 并调用 `DPC.requestPowerState` 之前的环节）进行干预 | 调用链路径已通过反编译确认（见 2.1、2.2），具体的可插入拦截点尚未逐行标定 |
| 路径二 | Hook `DisplayStateController.updateDisplayState`，在 `displayId == 1` 时替换返回值 | 81 行源码已完整获取（见 2.4），所有分支条件已知，具备直接实施的信息基础 |
| 路径三 | 调用 `overrideDozeScreenState` | 已确认该路径受 `mDisplayOffloadSession != null` 闸门约束（见 2.5），且未发现 Display #1 存在该 session 被赋值的证据，故该路径在当前已知条件下不具备生效基础 |

---

*本文档基于系统 jar 反编译结果整理，涉及的行号、方法签名、字段名均来自实际反编译代码，不含推测性内容。系统版本、编译批次不同可能导致具体行号或实现细节存在差异，建议在复现或进一步验证时以当前设备实际反编译结果为准。*
