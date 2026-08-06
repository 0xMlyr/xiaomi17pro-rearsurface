# 背屏 AOD（息屏常亮显示）探索记录

> **⚠️ 状态标记（2026-08-06）**：本文结论为 AOD 受权限壁垒限制**不可实现**，相关 AOD 代码已在 v5 最终版本移除。本文仅作探索记录，不代表当前代码包含任何 AOD 能力；当前无 AOD 相关 Hook / 广播 / 页面。

## 目标

让 Xiaomi 17 Pro 背屏在超时/电源键后保持低功耗常亮显示，不依赖 `com.xiaomi.subscreencenter` 进程运行。

---

## 探索路径汇总

### 路径 A：官方 Settings Key 直写

**做法**：写入官方 ThemeManager 使用的三个 Settings.Secure key。

| Key | 说明 |
|-----|------|
| `rear_doze_always_on` | AOD 总开关（0/1） |
| `rear_aod_mode_user_set` | 用户手动设置标记 |
| `subscreen_aod_auto_off_enable` | 智能显示自动关闭 |

**实现**：`SubscreenHook` 新增 `AOD` / `AOD_AUTO_OFF` 广播，在 system_server (UID 1000) 上下文中写入 `Settings.Secure.putInt()`。

**结果**：**完全无效**。开关写入成功，但背屏超时后依然全黑。

**失败原因**：`rear_doze_always_on` 是一个纯配置标记，不是自执行的命令。需要有消费者读取它并采取行动。该 key 的消费者既不在 ThemeManager（该 App 只写不读）、也不在 SubScreenCenter（SubScreenCenter 反编译源码中不包含任何对 `rear_doze_always_on` 的 ContentObserver 或读取逻辑）。真正的消费者身份未通过代码定位——可能在 SystemUI/MiuiSystemUI 等 framework 层组件中，这些组件未反编译。仅写入标记而不激活消费者，链路断裂。

---

### 路径 B：反射调用 SleepToken (acquireRearAodSleepToken)

**背景**：SubScreenCenter 的 DozeService 通过反射调用 WMS 的自定义扩展方法管理 SleepToken：

```java
// RunnableC0068e.java — 持有 token
IWindowManager wms = WindowManagerGlobal.getWindowManagerService();
wms.acquireRearAodSleepToken(1);  // displayId=1

// 释放 token
wms.releaseRearAodSleepToken(1);
```

Token 在 `DreamService.onDreamingStarted()` 中获取，`onDreamingStopped()` 中释放，全程由 TouchInteractionService 补位防止窗口关闭。

**做法**：在 `SubscreenHook` 中直接反射调用 `IWindowManager.acquireRearAodSleepToken(1)`。

**结果**：**不可靠/无效**。已通过实验验证，原因未精确定位，但最可能的原因是：

SleepToken 在 WMS 内部不是一个独立的互斥锁。它绑定了 DreamService 的 Binder death recipient：

```
DreamService (Binder) → WMS.registerDreamServiceToken()
  → WMS 将 token 关联到 DreamService 的生命周期
    → DreamService 进程死亡 → WMS 自动 release token
```

直接反射调用 `acquireRearAodSleepToken` 时：
- 没有注册 DreamService（未声明 `BIND_DREAM_SERVICE`，无 DreamManagerService 会话）
- WMS 可能在下一轮 `updatePowerStateLocked()` 中回收该 token
- 或 WMS 的权限/状态校验拒绝不来自 DreamManagerService 的 token 请求

该路径被标记为已探索但失败。

---

### 路径 C：PowerGroup / Doze State 干预

**背景**：已通过文档《小米17Pro背屏电源状态机_完整图谱_v2》掌握 PMS→DMS→DPC→DSC 完整链路。

**做法**：尝试在 DPC/DSC 层截停 Display #1 在 DOZE 状态而非全熄（state=3 而非 state=1）。

**结果**：**不可行**。经实验验证，一旦介入官方电源状态机内部：
- 背屏行为变得不可控
- 与系统原生电源逻辑产生竞态
- 主屏和背屏的 PowerGroup 隔离被破坏，状态漂移

该路径已确认不可行，标记为 hostile territory。

---

### 路径 D：注册 DreamService（完整复制 SubScreenCenter 架构）

**分析**：SubScreenCenter 的 AOD 依托 `android.service.dreams.DreamService` 标准框架。核心组件：

| 组件 | 类 | 行数 | 反编译质量 |
|------|-----|------|-----------|
| DreamService 主体 | `DozeService.java` | 280 | 100% 完整 |
| IScreenStateListener | `p074r2/e.java` | 22 | 标准 AIDL |
| 光线/接近传感器 | `p006b2/g.java` | 91 | 100% 完整 |
| 传感器调度管理 | `p006b2/f.java` | 78 | 100% 完整 |
| SleepToken 管理 | `RunnableC0068e.java` | — | 100% 完整 |
| 设置观察者系统 | `p074r2/r.java` | 93 | 100% 完整 |

**全部 AOD 路径代码可读，零方法反编译失败。**

**阻塞因素**：权限壁垒。SubScreenCenter 作为系统应用（位于 `/product/app/`，platform 签名）持有以下 signature 级权限，缺一不可：

```
BIND_DREAM_SERVICE      ← DreamService 绑定的前提，需系统签名
DEVICE_POWER            ← WakeLock / goToSleep
STATUS_BAR_SERVICE      ← TouchInteractionService
MONITOR_INPUT           ← 手势输入监听
INTERNAL_SYSTEM_WINDOW  ← AOD 遮罩窗口
+ 15 个 miui.* 自定义 signature 权限
```

作为 LSPosed 模块，我们在 system_server 内部可以绕过部分权限，但 `DreamService` 是框架管理的完整生命周期组件：
- 需要 DreamManagerService 启动
- 需要 `BIND_DREAM_SERVICE` 在 Manifest 中声明
- 依赖 WMS 的 DreamService token 机制与 SleepToken 联动

用 Hook 模拟一个 DreamService 生命周期等于自己实现 DreamManagerService——成本远超收益。

**结论**：权限层无解，该路径不可行。

---



## FLAG_KEEP_SCREEN_ON vs SleepToken：能力边界

| 机制 | 阻止的超时类型 | AOSP 层级 | 实现方 |
|------|--------------|-----------|--------|
| `FLAG_KEEP_SCREEN_ON` | PMS 用户 inactivity timeout（超时自动息屏） | Window flag，AOSP 标准 | SubDashboard（已实现） |
| `acquireRearAodSleepToken` | PMS.goToSleep() 主动调用（电源键、合盖） | WMS 自定义扩展，Xiaomi 私有 | SubScreenCenter via DreamService |

链路差异：

```
【超时自动息屏 — FLAG_KEEP_SCREEN_ON 生效】
  PMS.userActivityTimeout → 检查 Window flag → KEEP_SCREEN_ON? → 跳过 → 不熄

【电源键息屏 — FLAG_KEEP_SCREEN_ON 无效】
  电源键 → InputManager → PhoneWindowManager.interceptPowerKey()
    → PMS.goToSleep(POWER_BUTTON)
      → PMS.sleepPowerGroupLocked(groupId=1)
        → 检查 SleepToken? → 无 token → PowerGroup.sleepLocked() → Display #1 熄
```

`FLAG_KEEP_SCREEN_ON` 是建议性的窗口属性，挡不住硬件按键触发的 `goToSleep()` 调用。这是 AOSP 设计哲学——Window flag 挡策略，不挡用户意图。

---

## 最终方案：ForgedAodPage（伪 AOD + 传感器智能关闭）

### 设计原则

不介入电源状态机。在 Presentation 窗口存活的前提下（`FLAG_KEEP_SCREEN_ON` 阻止超时），通过传感器逻辑控制内容的显示/隐藏，利用 OLED 黑色不发光特性模拟 AOD 效果。

### 移植自 DozeService 的功能

| 功能 | 原始实现 | 移植方式 |
|------|---------|---------|
| 时钟显示 | MAML Widget | 纯 Java TextView，64sp HH:mm + 18sp 日期 |
| 接近传感器 (ID 33171227) | ≥1.0 遮挡→OFF, ==0.0 离开→恢复 | onSensorChanged → 文字淡入/淡出 |
| 光线传感器 (ID 33171129) | 1-2 弱光→OFF, 3 中等→5min 后 OFF, 4-5 强光→恢复 | 完全一致的状态机 |
| 弱光延迟闹钟 | 300000ms | `SystemClock.elapsedRealtime()` + 1s tick |
| 自动熄灭闹钟 | 90000ms | 同上，DisplayStateChanged 时重置 |
| 过渡动画 | Folme engine | `View.animate().alpha().setDuration(600)` |

### 架构位置

```
LSPound Module/app/.../servicepage/
├── DashboardPage.kt       ← 监控仪表盘
├── ScreenViewDebug.java   ← 标定画布
└── ForgedAodPage.java     ← 伪 AOD（本方案）
```

实现 `Page` 接口：`createView()` 渲染时钟 UI，`onAttach()` 注册传感器 + 启动 1s tick，`onDetach()` 释放全部资源。通过 Cycle Page 按钮切换到该页。

### 能力矩阵

| 场景 | ForgedAodPage 行为 |
|------|-------------------|
| 超时未操作 | 背屏持续显示（`FLAG_KEEP_SCREEN_ON`） |
| 按下电源键 | 背屏熄（无 SleepToken，与主屏同步熄灭） |
| 手机放进兜里 | 接近传感器触发 → 文字淡出 → OLED 纯黑 |
| 暗室中 | 光线传感器检测弱光 → 文字淡出 |
| 中等光照 5 分钟不变 | 文字淡出 |
| 拿出来/开灯 | 传感器恢复 → 文字淡入 |
| 90 秒无传感器事件 | 自动熄灭（auto-off timer） |

### 局限性

- **电源键/合盖强制息屏无法阻止**：需要 SleepToken + DreamService，权限不可达
- **CPU 不能 deep sleep**：渲染在正常 Presentation 窗口中进行，非真实 DOZE 模式
- **面板功耗接近真实 AOD**：OLED 黑色像素不发光，仅时钟数字几个白像素消耗极小电流

---

## 已废弃的代码

1. `SubscreenHook.java` 中的 `AOD` / `AOD_AUTO_OFF` 广播处理及 `setAodSwitch()` / `setAodAutoOff()` 方法——保留在源码中但无调用方
2. `MainActivity.kt` 中的 AOD / AOD Auto Off Switch 回调——UI 保留但 lambdas 为空操作

若后续发现 `rear_doze_always_on` 的 framework 消费者可通过其他方式激活，上述广播通道可立即恢复。

---

## 总结

背屏 AOD 是 SubDashboard 项目中第一个确认**受限于系统权限壁垒、无法通过 LSPosed Hook 完全实现**的功能。四条路径（Settings key、SleepToken 直调、状态机干预、DreamService 注册）逐一探索后均触达死胡同。工程上的妥协方案 `ForgedAodPage` 在 OLED 面板功耗层面接近真实 AOD，核心体验（超时不熄 + 传感器智能关闭）可用。

这项工作的价值在于完整测绘了 Xiaomi 私有 AOD 机制的边界，为未来 platform 签名场景或 LSPosed 框架能力升级保留了可直接对接的代码和知识。

---

## 最终探索：电源键的软件本质

### Ping-Pong 实验

通过 5s 唤醒/5s 息屏循环测试，在背屏亮阶段按下电源键：

1. **电源键按下后**：背屏立即熄灭
2. **下一个 5s WAKE 周期到来后**：背屏重新亮起

**结论**：电源键并非在硬件层（HAL/面板供电）切断了背屏，只是 PMS 下发了一个 `goToSleep()` 指令，将 `PowerGroup[1].wakefulness` 设为 `ASLEEP`。我们通过 `wakeUpWithDisplayId(1)` 随时可以写回来。

### PMS 状态机的写入竞态

PMS 的 `PowerGroup.wakefulness` 是一个无条件覆盖的共享变量——没有互斥锁、没有权限队列。多个写入者按最后写入时间决定胜负：

```
电源键: goToSleep() → sleepPowerGroupLocked(groupId=1) → wakefulness = ASLEEP
                            ↓
我们:    wakeUpWithDisplayId(1) → wakePowerGroupLocked(1) → wakefulness = AWAKE
```

后写者胜。SleepToken 在此架构中的唯一语义是：站在 `sleepPowerGroupLocked` 的入口，在写入 `wakefulness` 之前检查"是否有 DreamService 持有 token"，如果有则跳过本次 sleep。没有 token 的情形下，就是裸写竞态。

### Hook sleepPowerGroupLocked 的可行性分析

**理论可行**：Hook `PMS.sleepPowerGroupLocked(groupId)`，当 `groupId == 1` 且伪 AOD 模式下，直接 return 不执行。

**工程风险**：

1. **Token 安全模型缺失**：SubScreenCenter 的 SleepToken 绑定 DreamService 的 Binder death recipient——DreamService 进程死亡时 WMS 自动释放 token。自己维护的 `boolean tokenHeld` 无此保护：APK 崩溃后 `tokenHeld` 保持 `true`，导致背屏永不熄灭，只有重启手机能恢复。

2. **自锁问题**：我们的 `goToSleepWithDisplayId(1)`（用于主动息屏）也走 `sleepPowerGroupLocked(1)`。Hook 拦截会把自己的 sleep 也拦了——ToSleep 按钮失效。需要引入"放行窗口"机制，增加了竞态。

3. **替代的反制方案存在但不可接受**：不拦截 sleep，而是在 `handleDualScreenCoverEvent(isOn=false)` 回调中立即补一枪 `wakeUpWithDisplayId(1)`。电源键后 ~100ms 黑屏闪烁后恢复。但用户拒绝这种闪烁体验。

### 最终结论

AOD 探索到此终止。在 LSPosed 框架局限性下（无法以 platform 签名声明 DreamService + 无法访问 BIND_DREAM_SERVICE），背屏电源键强制息屏是**设计上不可完美规避的硬边界**。所有已知路径均已探索至死胡同：

| 路径 | 失败原因 |
|------|---------| 
| Settings Key 直写 | 消费者不在任何已反编译组件中 |
| SleepToken 反射调用 | 无 DreamService Binder 绑定，WMS 不认 |
| 电源状态机干预 | 竞态导致背屏行为失控 |
| DreamService 注册 | 需 platform 签名 + BIND_DREAM_SERVICE |
| Hook sleepPowerGroupLocked | 无安全的 token 生命周期管理 |
| sleep 后反制 wake | 约 100ms 闪烁，不可接受 |

所有 AOD 相关代码已在 v5 最终版本中移除。此项探索积累的逆向知识（DozeService 280 行完整逻辑、传感器状态机、IScreenStateListener 注册机制）存档于本文档，备将来复用。
