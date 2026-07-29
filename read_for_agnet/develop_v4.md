# SubDashboard v4 — 背屏完整控制

## 三项关键权力

| 权力 | API | 层级 | 方式 |
|---|---|---|---|
| **唤醒** | `PMS$BinderService.wakeUpWithDisplayId` | PMS 顶层 | LSPosed Hook 注入 → 反射 BinderService |
| **息屏** | `PMS$BinderService.goToSleepWithDisplayId` | PMS 顶层 | 同上 |
| **防息屏** | `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON` | Window 层 | 一行 flag |

---


## 二、防息屏：最终方案

### 历程

| 尝试 | 方法 | 结果 |
|---|---|---|
| 1 | `DSCM.SleepToken` (Binder transact 191) | Token 成功但未阻止息屏 — Token 防 DOZE→SLEEP，不防 ON→DOZE |
| 2 | Hook `dozePowerGroupLocked` | 签名匹配失败，Hook 不触发 |
| 3 | Hook `PowerGroup.dozeLocked` / `sleepLocked` | **system_server 崩溃，LSPosed 安全模式** |
| 4 | `PMS.userActivity(displayId=1)` 周期调用 | 无效 |
| 5 | `FLAG_KEEP_SCREEN_ON` | **成功** |

### 正确方式

```java
WindowManager.LayoutParams wlp = getWindow().getAttributes();
wlp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
```

原理：Android Framework 内置保护——任何带此 flag 的可见窗口都会自动阻止 PMS 的超时计时器。不需 Hook、不需反射、不需周期性任务。

**行为验证**（符合 AOSP 设计哲学——挡策略不挡意图）：

| 场景 | 结果 |
|---|---|
| 超时自动息屏 | 阻止 ✓ |
| `goToSleepWithDisplayId()` | 正常息屏 |
| 电源键锁屏 | 正常息屏 |
| 系统无操作自动锁屏 | 阻止 ✓ |

### 为什么之前没发现

一直研究 Hook 路线（DPC/DSC/PMS），不断向系统内部插入门闩。而这个 flag 是**系统自己给自己的门闩**——当 Presentation 带着它显示在 Display #1 上时，DPC 自动识别"这个 Display 正在被使用"，不启动超时。零侵入性、零副作用。


## 三、唤醒与息屏

### 发现路径

经历对 DPC（`setPowerMode`）、DSC（`updateDisplayState`）、DSCM（`handleWakeEvent`/`handleSleepEvent`）的多轮尝试，通过调用栈回溯定位到 PMS 的 `handleDualScreenCoverEvent` 统一调度器，最终上溯至 `PMS$BinderService` 的两个 Xiaomi 自定义方法。

### 调用方式

```java
// 获取 PMS 实例
Object cachedPms;  // 通过 Hook handleDualScreenCoverEvent 捕获

// 获取 BinderService
Field bsf = cachedPms.getClass().getDeclaredField("mBinderService");
bsf.setAccessible(true);
Object bs = bsf.get(cachedPms);

// 唤醒
XposedHelpers.callMethod(bs, "wakeUpWithDisplayId",
    SystemClock.uptimeMillis(), 5, "android.policy:KEY", "subscreen", 1);

// 息屏（仅 Display #1，主屏不受影响）
XposedHelpers.callMethod(bs, "goToSleepWithDisplayId",
    1, SystemClock.uptimeMillis(), 5, 0);
```

### 完整链路

```
PMS$BinderService.wakeUpWithDisplayId(displayId=1)
  → PMS.wakePowerGroupLocked(groupId=1)
    → powerGroup.wakeUpLocked()
      → DMS → DPC.setPowerMode(2) → DSC.updateDisplayState(policy=2) → HAL

PMS$BinderService.goToSleepWithDisplayId(displayId=1)
  → PMS.goToSleepInternal(groupIds=[1])
    → PMS.sleepPowerGroupLocked(groupId=1)
      → powerGroup.sleepLocked()
        → DMS → DPC.setPowerMode(1) → DSC.updateDisplayState(policy=0) → HAL
```

### UI 按钮

MainActivity 通过 `sendBroadcast` 跨进程通信 → SubscreenHook 的 BroadcastReceiver 接收 → 反射调 BinderService。

WAKE → `top.mlyr.subscreen.WAKE` / SLEEP → `top.mlyr.subscreen.SLEEP`


## 四、亮度调节

| 接口 | 访问 | 范围 |
|---|---|---|
| `/sys/class/backlight/panel1-backlight/brightness` | system_server 读写 | 0–4095 |

已验证读写成功。自动亮度由独立光线传感器 `tcs3760_sec_back` 闭环控制，直接写 sysfs 绕过自动亮度。


## 五、当前 Hook 审计

| Hook | 目标 | 进程 | 行为 | 过滤 | 风险 |
|---|---|---|---|---|---|
| `addWindowBegin` | WMS Stub | system_server | TYPE_PRESENTATION 放行 | `type == 2037` | LOW |
| `hasPermission` | WMS Stub | system_server | Display #1 授权 | `type == 2037 && displayId == 1` | VERY LOW |
| `handleDualScreenCoverEvent` | PMS | system_server | 捕获 PMS 实例 | 首次触发 | NONE |
| BroadcastReceiver | 系统 Context | system_server | 接收 WAKE/SLEEP 命令 | system_server 内部 | LOW |
| `Application.onCreate` | com.miui.home | 桌面进程 | 创建 Presentation | 仅 com.miui.home | LOW |
| `FLAG_KEEP_SCREEN_ON` | Presentation Window | — | 标准 API，非 Hook | — | NONE |


## 六、技术债务与未实现

- 亮度调节：sysfs 直写绕过自动亮度，未实现 AOD 下的 fine-grained 控制
- 保活：寄生 com.miui.home 稳定但代码耦合，独立 APK + FLAG_KEEP_SCREEN_ON 是更长期方向
