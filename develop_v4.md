# SubDashboard v4 — 背屏完全控制 + 架构分离

## 架构

```
┌─ LSPosed 模块 (system_server only, 锁定不动) ────┐
│ SubscreenHook                                     │
│   ├─ addWindowBegin → TYPE_PRESENTATION 仅本包    │
│   ├─ hasPermission → Display #1 仅本包             │
│   ├─ PMS 捕获 → BroadcastReceiver                 │
│   │   ├─ WAKE → wakeUpWithDisplayId(1)            │
│   │   ├─ SLEEP → goToSleepWithDisplayId(1)        │
│   │   └─ BRIGHTNESS → sysfs write                 │
│   └─ 零 polling / 零周期 / 零回调                  │
├───────────────────────────────────────────────────┤
│ xposed_scope: android only                         │
└───────────────────────────────────────────────────┘

┌─ APK (top.mlyr.subscreencenter) ─────────────────┐
│ ├─ DashboardService (ForegroundService)            │
│ │   └─ DashboardPresentation (metrics + 时间)      │
│ │       └─ FLAG_KEEP_SCREEN_ON                     │
│ ├─ BootReceiver (开机自启)                          │
│ └─ MainActivity                                    │
│     ├─ [Sleep] [Wake] 按钮                         │
│     ├─ [Keep Awake] 开关                           │
│     └─ [Brightness] 滑块 (50–2600)                 │
└───────────────────────────────────────────────────┘
```

## 背屏三项控制

| 权力 | 实现 | 层级 |
|---|---|---|
| **唤醒** | `wakeUpWithDisplayId(1)` | PMS BinderService |
| **息屏** | `goToSleepWithDisplayId(1)` | PMS BinderService |
| **防息屏** | `FLAG_KEEP_SCREEN_ON` | Window flag |

## 亮度调节

| 参数 | 值 |
|---|---|
| sysfs 路径 | `/sys/class/backlight/panel1-backlight/brightness` |
| 物理上限 | 4095 |
| **工作范围** | **50–2600** |
| 默认值 | 200 |

> **⚠️ 物理上限 4095 亮度过高。面板仅供 50–2600 安全区间使用，超出可能伤屏。**

### 实现方式

- 滑块通过广播传值 → SubscreenHook 收到 → 直接 `FileWriter` 写 sysfs
- system_server (UID 1000) 有完整 sysfs 读写权
- 滑块首次触摸时自动发 WAKE 唤醒背屏（便于暗屏调亮度）

### 与自动亮度的关系

背屏自带独立光线传感器 (`tcs3760_sec_back`)，自动亮度由 DPC 闭环控制。sysfs 直写绕过自动亮度——若要切换手动/自动，需操作 `Settings.System` 中的 `sub_display_screen_brightness_mode` 键（待后续实现）。

## 防息屏行为

| 场景 | 结果 |
|---|---|
| 超时自动息屏 | 阻止 ✓ |
| `goToSleepWithDisplayId()` | 正常执行 |
| 电源键锁屏 | 正常执行 |

## 安全性

| 机制 | 说明 |
|---|---|
| 窗口准入 | `addWindowBegin` type filter + `hasPermission` 仅对 `top.mlyr.subscreencenter` 放行 |
| 广播 IPC | sysfs write 在 system_server 层执行，App 层不接触文件系统 |

## 构建

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
adb reboot
```
