# SubDashboard v3 — 背屏完全控制

> **⚠️ 状态标记（2026-08-06）**：本文"单一 APK 三重身份"架构已被 v4 架构分离取代；`wakeUpWithDisplayId`/`goToSleepWithDisplayId` 电源控制结论仍有效（当前调用方式见 `docs/ref/REFERENCE.md`）。

## 环境信息

| 项目 | 值 |
|---|---|
| 设备 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| Android | 16 (SDK 36, HyperOS 3.0.315.0) |
| Root | KernelSU |
| LSPosed | minVersion 93 |
| 背屏 | 904×572, 450 dpi, Display #1 |
| 包名 | `top.mlyr.subscreen` |
| 编译 | `$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"; .\gradlew.bat installDebug` |

---

## 一、架构

### 单一 APK，三重身份

```
top.mlyr.subscreen.apk
├── SubscreenHook          → system_server: 权限绕过 + 唤醒/息屏控制
├── DesktopHook            → com.miui.home: 寄生渲染看板
└── MainActivity           → 桌面 UI: 手动唤醒/息屏按钮
```

### 进程关系

```
┌─ system_server ─────────────────────────────┐
│ SubscreenHook                                │
│   ├─ addWindowBegin → TYPE_PRESENTATION 放行 │
│   ├─ hasPermission  → Display #1 授权       │
│   └─ PMS 捕获 → BroadcastReceiver           │
│        ├─ WAKE  → wakeUpWithDisplayId(1)    │
│        └─ SLEEP → goToSleepWithDisplayId(1) │
└──────────────────────────────────────────────┘
         ↑ broadcast (跨进程)
┌─ top.mlyr.subscreen ────────┐
│ MainActivity                 │
│   [Simulate Wake] [Simulate Sleep] │
└──────────────────────────────┘

┌─ com.miui.home ─────────────────────────────┐
│ DesktopHook                                  │
│   └─ DashboardPresentation                  │
│        ├─ 时间 (1s)                          │
│        ├─ CPU 负载 (2s)                      │
│        ├─ RAM/Swap (3s)                      │
│        ├─ 温度 (3s)                          │
│        └─ 公网 IP (30s)                      │
└──────────────────────────────────────────────┘
```

---

## 二、关键突破：通过 PMS 顶层 API 控制背屏

### 发现路径

经历了对 DPC（`setPowerMode`）、DSC（`updateDisplayState`）、DSCM（`handleWakeEvent`/`handleSleepEvent`）的多轮 Hook 尝试后，通过调用栈回溯定位到统一的调度器——PMS 的 `handleDualScreenCoverEvent`。但该方法只是通知回调，真正执行动作的是它的调用方：`wakePowerGroupLocked` 和 `sleepPowerGroupLocked`。

进一步上溯发现 PMS 的 `BinderService`（`IPowerManager.Stub` 实现）有两个 Xiaomi 自定义方法：

```java
// PMS$BinderService
public void wakeUpWithDisplayId(long eventTime, int reason, String details,
                                 String opPackageName, int displayId)
public void goToSleepWithDisplayId(int displayId, long eventTime,
                                    int reason, int flags)
```

### 调用方式

通过反射获取 PMS 实例的 `mBinderService` 字段，再调用上述方法。运行在 system_server ClassLoader 下，LSPosed 已越过 hidden API 限制。

### 验证结果

| 操作 | API | 效果 |
|---|---|---|
| 唤醒 | `wakeUpWithDisplayId(uptime, 5, "KEY", "subscreen", 1)` | 稳定唤醒背屏 |
| 息屏 | `goToSleepWithDisplayId(1, uptime, 5, 0)` | 仅息屏背屏，不影响主屏 |

### 完整链路

```
PMS$BinderService.wakeUpWithDisplayId(displayId=1)
  → PMS.wakePowerGroupLocked(groupId=1)
    → PMS.handleDualScreenCoverEvent(true, 1, "KEY", reason)
      → PowerManagerServiceImpl.handleWakeEvent
        → DSCM.handleWakeEvent / isScreenSkippedWakeup
    → powerGroup.wakeUpLocked()
      → DMS → DPC.setPowerMode(2) → DSC.updateDisplayState(policy=2) → HAL

PMS$BinderService.goToSleepWithDisplayId(displayId=1)
  → PMS.goToSleepInternal(groupIds=[1])
    → PMS.sleepPowerGroupLocked(groupId=1)
      → PMS.handleDualScreenCoverEvent(false, 1, "sleepSource", reason)
        → PowerManagerServiceImpl.handleSleepEvent
          → DSCM.handleSleepEvent
      → powerGroup.sleepLocked()
        → DMS → DPC.setPowerMode(1) → DSC.updateDisplayState(policy=0) → HAL
```

---

## 三、SubscreenHook — system_server

### Hook 1: addWindowBegin（权限绕过）

Hook Xiaomi 的 `WindowManagerServiceStub.addWindowBegin`。
仅当 `type == 2037`（TYPE_PRESENTATION）时放行。
反射读 `mDisplayId` 做尽力过滤，`<=0 || ==1` 即允许。
非 2037 类型完全不干预。

### Hook 2: hasPermission（精确授权）

Hook `WindowManagerServiceStub.hasPermission`。
仅当 `type == 2037 && displayId == 1` 时返回 true。
参数自带 type/displayId，零反射。

### Hook 3: handleDualScreenCoverEvent（实例捕获）

PMS 的 `handleDualScreenCoverEvent` 观察者。仅在首次触发时捕获 PMS 实例并启动广播接收器。不修改任何行为。

### Broadcast 命令通道

`top.mlyr.subscreen.WAKE` / `top.mlyr.subscreen.SLEEP` 两路广播。
接收后通过反射取 PMS 实例的 `mBinderService` 字段，调用上述唤醒/息屏 API。

---

## 四、DesktopHook — com.miui.home

寄生在 `com.miui.home`（`android:persistent="true"` 系统进程）中。
Hook `Application.onCreate`，2 秒延迟后创建 `DashboardPresentation`。
纯 Java 构建 UI，纯黑背景 + 绿白文字。

### Dashboard 显示内容

| 指标 | 数据源 | 刷新 |
|---|---|---|
| 系统时间 | `SimpleDateFormat` | 1s |
| CPU 负载 | `/proc/stat` 差值法 | 2s |
| RAM/Swap | `/proc/meminfo` | 3s |
| 温度 | `/sys/class/thermal/` 扫描 | 3s |
| 公网 IP | `api.ipify.org` HTTP GET | 30s |

### 刷新控制

`DisplayListener` 监测 Display #1 状态：熄屏停止所有刷新循环，亮屏恢复。
`refreshing` 标志防重复调度叠加。

---

## 五、文件结构

```
app/src/main/
├── AndroidManifest.xml              (LSPosed 元数据 + Launcher Activity)
├── assets/xposed_init               (SubscreenHook + DesktopHook)
│
├── java/top/mlyr/subscreen/
│   ├── SubscreenHook.java           (system_server: 权限+控制, 148行)
│   ├── DesktopHook.java             (com.miui.home: 看板渲染, 550行)
│   └── MainActivity.java            (桌面UI: 唤醒/息屏按钮, 48行)
│
└── res/values/
    ├── arrays.xml                   (scope: android + com.miui.home)
    ├── strings.xml
    └── themes.xml
```

---

## 六、背屏电源状态机知识图谱

详见 `develop_subscreencontrol.md` 和 `小米17Pro背屏电源状态机_完整图谱.md`。

核心层级：
```
PMS (wakePowerGroupLocked / sleepPowerGroupLocked)
  → DMS (DisplayGroup 路由, FLAG_OWN_CONTENT_ONLY 隔离)
    → DPC (3166行状态机, setPowerMode / setScreenState)
      → DSC (81行纯函数, policy→state)
        → HAL → sysfs backlight
```

DSCM (`DualScreenCoverManager`) 是通知回调层，非控制层。
Display #1 有独立 PowerGroup (groupId=1) 和两层隔离（PowerGroup + FLAG_OWN_CONTENT_ONLY）。

---

## 七、已知可用的 sysfs 接口

| 文件 | 访问权限 | 范围 |
|---|---|---|
| `/sys/class/backlight/panel1-backlight/brightness` | 读写 | 0–4095 |
| `/sys/class/backlight/panel1-backlight/bl_power` | 只读 | SELinux 限制写 |

---

## 八、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
adb reboot
```

首次安装后在 LSPosed Manager 中启用模块，作用域勾选 `android` 和 `com.miui.home`，重启。
后续更新仅需 `installDebug` + 重启，Hook 不变时只需 `force-stop com.miui.home`。
