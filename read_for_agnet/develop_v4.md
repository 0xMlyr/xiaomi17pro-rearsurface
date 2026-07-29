# SubDashboard v4 — 背屏完全控制 + 架构分离

## 概述

SubDashboard 是 Xiaomi 17 Pro 背屏的全功能控制与监控模块。v4 实现了**架构分离**：LSPosed 模块专职权限绕过与电源控制，独立 APK 承载全部业务逻辑。

## 架构

```
┌─ LSPosed 模块 (最小化，锁定不动) ──────────────┐
│ SubscreenHook → system_server                   │
│   ├─ addWindowBegin → TYPE_PRESENTATION 放行    │
│   │   (仅本包 top.mlyr.subscreencenter)          │
│   ├─ hasPermission → Display #1 授权            │
│   │   (仅本包 top.mlyr.subscreencenter)          │
│   └─ PMS 捕获 → BroadcastReceiver               │
│        └─ WAKE/SLEEP (signature 权限保护)        │
├─────────────────────────────────────────────────┤
│ xposed_init: SubscreenHook only                 │
│ xposed_scope: android only                      │
└─────────────────────────────────────────────────┘

┌─ 独立 APK (top.mlyr.subscreencenter) ──────────┐
│ ├─ DashboardService (ForegroundService)          │
│ │   └─ DashboardPresentation (metrics +时间)     │
│ │       └─ FLAG_KEEP_SCREEN_ON (防自动息屏)     │
│ ├─ BootReceiver (开机自启)                       │
│ └─ MainActivity                                  │
│     ├─ [Sleep] [Wake] → sendBroadcast(COMMAND)   │
│     └─ [Keep Awake] → 直接控制 window flag       │
└─────────────────────────────────────────────────┘
```

**迭代方式**：App 层 `installDebug` + `am force-stop; am start`，无需碰 LSPosed。

## 背屏三项控制

| 权力 | 实现 | 层级 |
|---|---|---|
| **唤醒** | `PMS$BinderService.wakeUpWithDisplayId(1)` | PMS 顶层 |
| **息屏** | `PMS$BinderService.goToSleepWithDisplayId(1)` | PMS 顶层 |
| **防息屏** | `FLAG_KEEP_SCREEN_ON` | Window 层 |

### 唤醒/息屏

通过反射访问 PMS 的 `mBinderService` 调用两个 Xiaomi 自定义方法：

```java
// 唤醒
wakeUpWithDisplayId(uptimeMillis, 5, "android.policy:KEY", "subscreen", 1)

// 息屏 (仅 Display #1, 主屏不受影响)
goToSleepWithDisplayId(1, uptimeMillis, 5, 0)
```

### 防息屏行为

```
FLAG_KEEP_SCREEN_ON 行为:
  超时自动息屏    → 阻止 ✓
  goToSleepWithDisplayId() → 正常执行
  电源键锁屏      → 正常执行
```

符合 AOSP 设计哲学——挡策略不挡用户意图。

## 安全性

| 机制 | 说明 |
|---|---|
| 窗口准入 | `hasPermission` 仅对 `top.mlyr.subscreencenter` 放行 |
| 广播 IPC | `signature` 权限 `top.mlyr.subscreen.COMMAND` 保护 |
| 最小注入 | LSPosed 仅 Hook system_server，不介入 com.miui.home |

## 构建

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
adb reboot
```

首次安装后 LSPosed scope 勾选 `android`，重启。后续 App 层迭代 `installDebug` + `am force-stop top.mlyr.subscreencenter; am start`。
