# 背屏双击触摸事件 — 客观发现记录

> 本文档基于对 `miui-services.jar` 反编译源码的完整阅读，所有内容均为已验证的客观事实。  
> 凡标注"未确认"或"推断"的条目均明确声明，不作为定论使用。

---

## 一、核心发现：WAKE 和 SLEEP 是两条完全独立的输入管线

屏幕 OFF 时的双击唤醒走 **Key Event** 管线；屏幕 ON 时的双击息屏走 **Motion Gesture** 管线。两者在输入类型、入口类、调用方式上完全不同。

| 维度 | WAKE（息屏→亮屏） | SLEEP（亮屏→息屏） |
|---|---|---|
| **输入类型** | `KeyEvent` | `MotionEvent` |
| **入口类** | `PhoneWindowManagerStubImpl` | `MiuiSubscreenDoubleTapGesture` |
| **触发条件** | `event.isWakeKey() && displayId == 1` | 双点手势识别（距离阈值 100px、时间间隔阈值 400ms） |
| **调用链** | 同步: `DisplayTurnoverManager.wakeUpFromKey` → `PowerManager.wakeUp` | 直接: `PowerManager.goToSleep(1, time, 6, 0)` |
| **PMS路径** | `wakeUpWithDisplayId` → `wakePowerGroupLocked` (同步) | `goToSleepInternal` → `dozePowerGroupLocked` → Handler MSG_SANDMAN → `handleRearSandman` → `sleepPowerGroupLocked` (异步) |
| **PMS层用时** | 单次方法调用 | 经 Handler post → Sandman → 多次 wakefulness 状态切换 |

---

## 二、源文件索引

以下所有结论均来自以下反编译源文件。无其他文件依赖。

| 文件 | 绝对路径 |
|---|---|
| `MiuiSubscreenDoubleTapGesture.java` | `Decompile File\miui-services-decompiled\sources\com\miui\server\input\gesture\multifingergesture\gesture\MiuiSubscreenDoubleTapGesture.java` |
| `MiuiSubScreenMultiFingerGestureManager.java` | `Decompile File\miui-services-decompiled\sources\com\miui\server\input\gesture\multifingergesture\MiuiSubScreenMultiFingerGestureManager.java` |
| `PhoneWindowManagerStubImpl.java` | `Decompile File\miui-services-decompiled\sources\com\android\server\policy\PhoneWindowManagerStubImpl.java` |
| `DisplayTurnoverManager.java` | `Decompile File\miui-services-decompiled\sources\com\android\server\policy\DisplayTurnoverManager.java` |
| `PowerManagerService.java` | `Decompile File\decompiled\services\sources\com\android\server\power\PowerManagerService.java` |
| `PowerGroup.java` | `Decompile File\decompiled\services\sources\com\android\server\power\PowerGroup.java` |
| `PowerManager.java` | `Decompile File\decompiled\framework\sources\android\os\PowerManager.java` |
| `PowerManagerServiceImpl.java` | `Decompile File\miui-services-decompiled\sources\com\android\server\power\PowerManagerServiceImpl.java` |
| `DualScreenCoverManager.java` | `Decompile File\miui-services-decompiled\sources\com\android\server\display\DualScreenCoverManager.java` |

---

## 三、SLEEP 路径：`MiuiSubscreenDoubleTapGesture`（双击息屏）

### 3.1 类结构

**文件**: `MiuiSubscreenDoubleTapGesture.java` (行 1–113)  
**包**: `com.miui.server.input.gesture.multifingergesture.gesture`  
**实现接口**: `MiuiSubScreenMultiFingerGestureListener`

```java
public class MiuiSubscreenDoubleTapGesture implements MiuiSubScreenMultiFingerGestureListener {
```

### 3.2 关键常量

| 常量 | 值 | 行 | 含义 |
|---|---|---|---|
| `SUB_DISPLAY_ID` | `1` | 25 | 目标屏幕 ID（背屏） |
| `DISTANCE_THRESHOLD` | `100.0f` | 27 | 两个触摸点之间的最大允许距离（像素） |
| `INTERVAL_TIME_THRESHOLD` | `400` | 28 | 两次点击之间的最大允许时间间隔（毫秒） |
| `STATUS_IDLE` | `0` | — | 手势状态：空闲 |
| `STATUS_FIRST_DOWN` | `1` | — | 手势状态：第一次按下 |
| `STATUS_FIRST_UP` | `2` | — | 手势状态：第一次抬起 |
| `STATUS_SECOND_DOWN` | `3` | — | 手势状态：第二次按下 |

### 3.3 手势禁用黑名单（行 35–41）

当以下应用处于前台时，双击息屏手势被自动禁用。原因（编者推断）：这些应用可能独占触控或在手势识别中有冲突，故 Xiaomi 在源码级硬编码禁用手势。

```java
private static final String[] PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE = {
    "com.android.power.coverguide_1",    // 合盖引导
    "com.android.camera",               // 相机
    "com.miui.gallery",                 // 相册
    "com.miui.mediaviewer",             // 媒体查看器
    "com.xiaomi.aiasst.vision",         // 小爱视觉
    "com.xiaomi.smarthome"              // 米家
};
```

### 3.4 手势状态机（`onPointerEvent`，行 68–113）

入口: `public void onPointerEvent(MotionEvent event)` — 行 68。

每次接收到 `MotionEvent` 后执行以下状态转移：

**`mStatus == 0` (IDLE) → 1 (FIRST_DOWN)**
- 触发条件: `event.getAction() == 0` (ACTION_DOWN)
- 行为: 记录第一个触摸点的坐标和时间 → `mStatus = 1`

**`mStatus == 1` (FIRST_DOWN) → 2 (FIRST_UP)**
- 触发条件: `event.getAction() == 1` (ACTION_UP)
- 判定: `isDistanceThreshold(x, y)` — 抬起位置与按下位置的距离 ≤ 100px
- 通过: `mStatus = 2`，记录 `mUpTime = new Date()`
- 未通过: `mStatus = 0`（重置，此次双击判定失败）

**`mStatus == 2` (FIRST_UP) → 3 (SECOND_DOWN)**
- 触发条件: `event.getAction() == 0` (第二个 ACTION_DOWN)
- 判定: 两个条件必须同时满足：
  - `isIntervelTimeThreshold(mDownTime)`: 当前时间与第一次 DOWN 的时间差 ≤ 400ms
  - `isDistanceThreshold(x, y)`: 第二次 DOWN 与第一次 DOWN 的距离 ≤ 100px
- 通过: `mStatus = 3`
- 未通过: 以当前点为新的起点，`mStatus = 1`（识别为新的首次点击）

**`mStatus == 3` (SECOND_DOWN) → 执行 SLEEP**
- 触发条件: `event.getAction() == 1` (第二个 ACTION_UP)
- 四重门控检查（行 94–106）：
  1. `mSetGestureEnable` — 外部开关（通过 `setBackscreenDoubleTapEnable()` 设置）
  2. `mGestureEnable` — 当前前台应用不在黑名单中
  3. `mIsFlagEnable` — 当前焦点窗口未设置 `inputMiuiFlags & 256` 标志位
  4. `isIntervelTimeThreshold(mUpTime)`: 当前时间与第一个 UP 的时间差 ≤ 400ms
  5. `isDistanceThreshold(x, y)`: 第二个 UP 与第二个 DOWN 的距离 ≤ 100px
- 全部通过后，**行 105**:
  ```java
  this.mPowerManager.goToSleep(1, event.getEventTime(), 6, 0);
  ```
  参数解读: `displayId=1`（背屏）、`reason=6`、`flags=0`
- 最终: `mStatus = 0`（手势状态机重置）

### 3.5 外部控制接口

**启用/禁用手势** (行 32):

```java
public void setBackscreenDoubleTapEnable(boolean enable) {
    this.mSetGestureEnable = enable;
}
```

这是一个简单 setter，无同步锁。其调用方：

- `MiuiSubScreenMultiFingerGestureManager.setBackscreenDoubleTapEnable(boolean)` (行 58–59) — 暴露为公开静态方法
- `DualScreenCoverManager.enableBackScreenDoubleTapGotoSleep()` (行 532–536) — 在移除 cover 视图时恢复手势
- `DualScreenCoverManager` 内部多处（行 401、443 等）— 在显示 cover 时禁用手势

### 3.6 应用程序焦点检测（行 52–55）

```java
private void setGestureEnableByComponent(MotionEvent event) {
    ComponentName componentName = new ComponentName(pkg, cls);
    this.mGestureEnable = !Arrays.asList(PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE)
        .contains(componentName.getPackageName());
}
```

当前台应用包名在黑名单中时，`mGestureEnable = false`，手势被禁用。

### 3.7 SLEEP 完整调用链

```
MiuiSubscreenDoubleTapGesture.onPointerEvent(:68)
  → [行 105] PowerManager.goToSleep(1, eventTime, 6, 0)
    → [Binder IPC] PowerManagerService$BinderService.goToSleepWithDisplayId(:6118)
      → goToSleepInternal(groupId=1, ...) (:7053)
        → dozePowerGroupLocked(PowerGroup{groupId=1}, ...) (:2161)
          → PowerGroup.dozeLocked() (:276)
            → setWakefulnessLocked(3 = DOZING) (:287)
              → onWakefulnessChangedLocked() (:441)
                → updatePowerStateLocked() (:2512)
                  → updateDreamLocked() (:2539)
                    → scheduleSandmanLocked() (:3334)
                      → mHandler.sendMessage(MSG_SANDMAN=2, arg1=1) (:3354)
                        → PowerManagerHandlerCallback.handleMessage() case 2 (:5418)
                          → handleRearSandman(groupId=1) (:5420)
                            → [行 3465] sleepPowerGroupLocked(PowerGroup{groupId=1}, ...)
                              → PowerGroup.sleepLocked() (:300)
                                → setWakefulnessLocked(0 = ASLEEP) (:308)
```

**注意**: `handleRearSandman` 中行 3465 的条件分支:

```java
// PowerManagerService.java 行 3463-3466
if (!mRearAlwaysOnEnabled  && powerGroup.getGroupId() == 1 && wakefulness == 3) {
    Slog.i(TAG, "groupId[" + groupId + "] aod is close, and just go to sleep directly.");
    sleepPowerGroupLocked(powerGroup, ..., 2, 1000);
}
```

当背屏 AOD 关闭时，`handleRearSandman` 会直接调用 `sleepPowerGroupLocked` 跳过 dream 阶段。若 AOD 开启，还可能走 attention timeout（行 3526）或 doze-not-dreaming（行 3550）分支，但最终均收束到 `sleepPowerGroupLocked`。

---

## 四、WAKE 路径：Key Event 管线（双击唤醒）

### 4.1 `PhoneWindowManagerStubImpl`（行 132–141）

**文件**: `PhoneWindowManagerStubImpl.java`  
**包**: `com.android.server.policy`  
**实现接口**: `PhoneWindowManagerStub`

```java
// 行 55
private int SUB_DISPLAY_ID = 1;

// 行 57
private final boolean mSupportSubScreen = MiuiMultiDisplayTypeInfo.isIndependentRearDevice();

// 行 132-141
public boolean interceptKeyBeforeQueueing(KeyEvent event) {
    if (this.mSupportSubScreen
        && this.mDisplayTurnoverManager != null
        && event != null
        && event.isWakeKey()
        && event.getDisplayId() == this.SUB_DISPLAY_ID) {

        if (event.getAction() == 0) {
            this.mDisplayTurnoverManager.wakeUpFromKey(
                this.SUB_DISPLAY_ID,
                event.getEventTime(),
                event.getKeyCode()
            );
            return true;
        }
        return true;
    }
    return false;
}
```

**五重门控条件**:
1. `mSupportSubScreen == true` — 设备是独立背屏设备（`MiuiMultiDisplayTypeInfo.isIndependentRearDevice()`）
2. `mDisplayTurnoverManager != null` — DTM 实例已创建
3. `event != null` — 空安全
4. `event.isWakeKey() == true` — 事件为唤醒键（`KEYCODE_WAKEUP=224` 或 `KEYCODE_POWER=26` 等）
5. `event.getDisplayId() == 1` — 事件来自背屏

**行为**: 
- `ACTION_DOWN`（`action == 0`）: 调用 `DTM.wakeUpFromKey(1, eventTime, keyCode)` 并消费事件（返回 true）
- `ACTION_UP` 或其他: 消费事件但不调用 wake

**事件来源** (未在源码中完全确认，依据 Android 框架常规路径推断):  
屏幕 OFF 时双击触控 → 内核/固件识别为 `KEY_WAKEUP` → `PhoneWindowManager.interceptKeyBeforeQueueing` → `PhoneWindowManagerStubImpl.interceptKeyBeforeQueueing`。此推断待验证。

### 4.2 `DisplayTurnoverManager.wakeUpFromKey`（行 95–105）

**文件**: `DisplayTurnoverManager.java`  
**包**: `com.android.server.policy`  
**实现接口**: `SensorEventListener`（与触控无关，用于翻身静音传感器）

```java
// 行 95-105
public boolean wakeUpFromKey(int displayId, long eventTime, int keyCode) {
    int displayIdToWake = displayId == -1 ? 0 : displayId;
    int reason = keyCode == 26 ? 1 : 6;
    String detail = "android.policy:" + (keyCode == 26 ? "POWER" : "KEY");
    this.mPowerManager.wakeUp(eventTime, reason, detail, displayIdToWake);
    if (displayIdToWake == 1) {
        this.mBackTapSensorWrapper.onSubScreenPowerStateChanged();
    }
    Slog.d(TAG, "wakeUpFromKey displayId = " + displayIdToWake);
    return true;
}
```

**逻辑**:
1. 若 `displayId == -1` 则默认转到主屏 display 0
2. 若 `keyCode == 26`（`KEYCODE_POWER`）→ `reason=1`（`POWER_BUTTON`），否则 `reason=6`
3. detail 字符串: `"android.policy:KEY"` 或 `"android.policy:POWER"`
4. 调用标准 API `PowerManager.wakeUp(time, reason, detail, displayIdToWake)`
5. 若目标 display 为背屏（displayId=1），通知 `BackTapSensorWrapper` 电源状态变化

### 4.3 WAKE 完整调用链

```
背屏 KEY_WAKEUP (displayId=1)
  → PhoneWindowManagerStubImpl.interceptKeyBeforeQueueing(:132)
    → DisplayTurnoverManager.wakeUpFromKey(1, eventTime, keyCode) (:95)
      → PowerManager.wakeUp(time, reason=6, "android.policy:KEY", displayId=1)
        → [Binder IPC] PowerManagerService$BinderService.wakeUpWithDisplayId(:6053)
          → wakePowerGroupLocked(PowerGroup{groupId=1}, ...) (:2095)
            → handleDualScreenCoverEvent(true, groupId=1, ...) (:2137)
            → powerGroup.wakeUpLocked() (:2140)
```

---

## 五、DTM 的非触控职责（翻身静音 / 传感器事件）

`DisplayTurnoverManager` 的主体功能是**翻身静音**而不是双击处理。它实现 `SensorEventListener`，监听加速度计、陀螺仪、重力传感器和 Xiaomi 自定义的 "screen-down sensor"（传感器 ID 33171037）。

**要点**:
- `wakeUpFromKey` 是 DTM 中唯一与触控直接相关的公共方法
- DTM **不包含**任何 sleep 方法——双击息屏完全不由 DTM 处理
- DTM 通过 SensorEventListener 监听姿态传感器实现"翻转手机→静音/息背屏"功能
- 常量 `CODE_TURN_OFF_SUB_DISPLAY = 16777211` 和 `CODE_TURN_ON_SUB_DISPLAY = 16777212` 用于翻身场景的原始 Binder 通信，与双击无关

---

## 六、由调用栈观测验证的入口点对比

以下是我们自定义 Hook（`wakePowerGroupLocked` / `sleepPowerGroupLocked` probe）**实际抓取到的调用栈**:

### WAKE 实测调用栈 (双击唤醒, 2026-08-01 00:07:36)

```
DisplayTurnoverManager.wakeUpFromKey(DisplayTurnoverManager.java:128)
  ← PhoneWindowManagerStubImpl.interceptKeyBeforeQueueing(PhoneWindowManagerStubImpl.java:160)
  ← PowerManager.wakeUp(PowerManager.java:1750)
  ← PMS$BinderService.wakeUpWithDisplayId(PowerManagerService.java:7328)
  ← wakePowerGroupLocked(PowerGroup, ...)
```

**验证了 DTM + PhoneWindowManagerStubImpl 的 Key Event 路径。**

### SLEEP 实测调用栈 (双击息屏, 2026-08-01 00:07:46)

```
PowerManagerService.handleRearSandman(PowerManagerService.java:4300)
  ← PowerManagerHandlerCallback.handleMessage(PowerManagerService.java:6557)
  ← Handler.dispatchMessage(Handler.java:110)
  ← sleepPowerGroupLocked(PowerGroup{groupId=1}, ...)
```

**验证了 SLEEP 路径不含 DTM 或 PhoneWindowManagerStubImpl**——这是 `MiuiSubscreenDoubleTapGesture` 触发的 `goToSleep` → `handleRearSandman` → `sleepPowerGroupLocked` 的异步路径。调用栈中 `handleRearSandman` 出现在 Handler 消息处理的下一帧，证实了这是异步调度。

---

## 七、手势管理器注册体系

### 7.1 `MiuiSubScreenMultiFingerGestureManager`

- 行 20: `private int NEED_DISPLAY_ID = 1`
- 行 28: 将 `MiuiSubscreenDoubleTapGesture` 注册为 `MiuiGestureMonitor` 的 pointer 事件监听器
- 行 58–59: 暴露 `setBackscreenDoubleTapEnable(boolean)` 为静态方法

### 7.2 `MiuiGestureMonitor`

- 运行在 InputReader 管线中，直接接收 pointer 事件
- 按 displayId 过滤和分发手势事件
- 具体注册机制未在本轮反编译中详细追踪

---

## 八、可用的干预点

| 干预点 | 文件 | 行 | 类型 | 影响范围 |
|---|---|---|---|---|
| `MiuiSubscreenDoubleTapGesture.setBackscreenDoubleTapEnable(false)` | MiuiSubscreenDoubleTapGesture.java | 32 | public API | 精确关闭背屏双击手势，不影解其它触控 |
| `MiuiSubScreenMultiFingerGestureManager.setBackscreenDoubleTapEnable(false)` | MiuiSubScreenMultiFingerGestureManager.java | 58 | public static API | 静态入口，可直接调用 |
| `PhoneWindowManagerStubImpl.interceptKeyBeforeQueueing` | PhoneWindowManagerStubImpl.java | 132 | Hook 点 | 可拦截 WAKE Key Event |
| `DisplayTurnoverManager.wakeUpFromKey` | DisplayTurnoverManager.java | 95 | Hook 点 | 可拦截 WAKE 调用 |
| `MiuiSubscreenDoubleTapGesture.onPointerEvent` | MiuiSubscreenDoubleTapGesture.java | 68 | Hook 点 | 可拦截 SLEEP Motion Event |

**推荐策略**: 使用已有的 `setBackscreenDoubleTapEnable` API 控制手势开关，这是系统自身的设计意图（`DualScreenCoverManager` 已在用），无需额外 Hook 即可与系统原生行为兼容。

---

## 九、尚未验证或未追踪的项目

以下问题在本次源码分析范围外，保留下次反编译验证：

1. `MiuiGestureMonitor` 的具体注册机制和 InputReader 对接方式 — 未追踪
2. KEY_WAKEUP 事件的来源（内核固件层还是 InputReader 生成）— 未确认
3. `MiuiMultiDisplayTypeInfo.isIndependentRearDevice()` 的判定条件 — 未追踪
4. `BackTapSensorWrapper` 的完整功能和内部状态 — 未追踪
5. `inputMiuiFlags` 标志位 256 的具体含义 — 未确认
6. `MiuiSubScreenMultiFingerGestureManager` 的 InputMonitor 注册管线 — 未详细追踪

---

*本文档仅基于反编译源码的客观事实记录。涉及的行号对应 Xiaomi 17 Pro HyperOS 3.0.315.0 的 `miui-services.jar` 和 `services.jar`。系统版本差异可能导致行号变化。*

---

## 十、双击手势禁用黑名单（与应用层集成相关）

### 10.1 系统已有的黑名单

`MiuiSubscreenDoubleTapGesture` 行 35–41 硬编码了 `PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE`：

```java
private static final ArrayList<String> PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE = new ArrayList<>();
static {
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add("com.android.power.coverguide_1");
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add(AccessController.PACKAGE_CAMERA);
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add(AccessController.PACKAGE_GALLERY);
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add("com.miui.mediaviewer");
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add("com.xiaomi.aiasst.vision");
    PACKAGE_WITHOUT_DOUBLE_TAP_GESTURE.add("com.xiaomi.smarthome");
}
```

当这些应用包名的 Activity 获取焦点时，`onFocusedWindowChanged`（行 139–165）将 `mGestureEnable` 设为 `false`，双击手势被完全禁用。离开这些应用后自动恢复。这是系统级行为，不由 SubDashboard 控制。

### 10.2 与 SubDashboard 的交互

我们的 v7 架构通过 Hook `goToSleepWithDisplayId(reason=6)` 和 `wakeUpWithDisplayId(reason=6)` 拦截双击并 relay UserDoubleClick。

**关键事实**：我们的 Hook 拦截的是 PMS 层的 sleep/wake 调用——无论 `MiuiSubscreenDoubleTapGesture` 的 `mGestureEnable` 是 true 还是 false，无论系统是否检测为双击手势，只要最终有 `reason=6` 且 `displayId=1` 的 PMS 调用，我们就拦截。反过来，如果系统层禁用了手势（黑名单应用在前台），就不会有 PMS 调用产生，我们的 Hook 也不会触发——行为与预期一致。

**潜在风险**：系统其他组件可能也通过 `reason=6` 触发放背屏的 sleep/wake——当我们的 Hook 无条件拦截 `reason==6 && displayId==1` 时，以下场景可能受影响（均为推测，未经实测验证）：

- 系统相机/手电筒启动时是否操作 back display power
- 某些 MIUI 定制功能是否通过同一通道控制背屏
- 第三方应用通过反射调用 `PowerManager.goToSleep(1, ...)` 时也会被拦截

**缓解方向**（若将来发现冲突）：
- 在 Hook 中增加状态机状态感知（需将状态同步到 system_server 侧）
- 或只拦截来自 `MiuiSubscreenDoubleTapGesture` 路径的调用（通过调用栈判断 caller）

当前未发现任何实际冲突，保持无条件拦截。此条目记录备查。
