# SubDashboard — Xiaomi 17 Pro Rear Display Dashboard & Controller

An LSPosed module that unlocks and fully controls the Xiaomi 17 Pro rear sub-screen for third-party content rendering, system monitoring, and active power management.

## Features

- **Bypass WindowManager restrictions** — Allows `TYPE_PRESENTATION` windows on the rear display (Display #1) from any app
- **Always-on dashboard** — Renders CPU load, RAM/Swap, thermal, public IP, and system time on the rear display via `com.miui.home` process injection (zero additional background processes)
- **Active power control** — Wake up or put the rear display to sleep on demand through PMS-level API calls
- **Lightweight pure module** — No persistent app process; all rendering runs inside the persistent `com.miui.home` system process

## Device Requirements

| Item | Value |
|---|---|
| Device | Xiaomi 17 Pro (25098PN5AC / "pandora") |
| OS | Android 16 (SDK 36) / HyperOS 3.0 |
| Root | KernelSU |
| LSPosed | minVersion 93 |
| Rear Display | 904×572 px, 450 dpi |

## How It Works

### Architecture

```
SubDashboard.apk
├── SubscreenHook    → system_server
│   ├── addWindowBegin / hasPermission bypass
│   ├── PMS instance capture
│   └── BroadcastReceiver → wakeUpWithDisplayId(1) / goToSleepWithDisplayId(1)
│
├── DesktopHook      → com.miui.home (persistent system process)
│   └── DashboardPresentation (CPU, RAM, Temp, IP, Time)
│
└── MainActivity     → Launcher UI (manual Wake / Sleep buttons)
```

### Display Power Control

Wake and sleep use the official PMS `BinderService` API — the same calls the system uses for hardware double-tap wake/sleep:

```java
// WAKE
wakeUpWithDisplayId(uptime, 5, "android.policy:KEY", "subscreen", 1)

// SLEEP (displayId=1 only, main display unaffected)
goToSleepWithDisplayId(1, uptime, 5, 0)
```

### Dashboard Metrics

| Metric | Source | Refresh |
|---|---|---|
| Time | `SimpleDateFormat` | 1s |
| CPU | `/proc/stat` delta | 2s |
| RAM / Swap | `/proc/meminfo` | 3s |
| Thermal | `/sys/class/thermal/` | 3s |
| Public IP | `api.ipify.org` | 30s |

Screen-aware: refresh pauses when the rear display is OFF.

## Build & Install

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
.\gradlew.bat installDebug
adb reboot
```

### LSPosed Activation

1. Open LSPosed Manager → Modules → SubDashboard
2. Enable module
3. Set scope: **System Framework (android)** + **com.miui.home**
4. Reboot

Subsequent app-layer updates only require `installDebug` + `am force-stop com.miui.home` (no reboot needed unless hook code changed).

## File Structure

```
app/src/main/
├── AndroidManifest.xml
├── assets/xposed_init
│
├── java/top/mlyr/subscreen/
│   ├── SubscreenHook.java          ← system_server: permissions + power control
│   ├── DesktopHook.java            ← com.miui.home: dashboard rendering
│   └── MainActivity.java           ← Launcher: Wake / Sleep buttons
│
└── res/values/
    ├── arrays.xml                  ← xposed_scope: android, com.miui.home
    └── strings.xml
```

## Technical Details

- **Hook points**: `WindowManagerServiceStub.addWindowBegin`, `hasPermission` (Xiaomi vendor extension); `PowerManagerService.handleDualScreenCoverEvent` (observer for PMS instance capture)
- **Dashboard rendering**: Pure Java UI, no XML layouts, runs inside `com.miui.home`'s persistent process
- **Power state machine**: Full understanding of PMS → DMS → DPC → DSC → HAL chain (see `develop_v3.md` and `develop_subscreencontrol.md`)
- **Display cutout**: Left-side camera notch (296px inset), four rounded corners (97px radius), accessible via `DisplayCutout` API

## Documentation

| File | Content |
|---|---|
| `develop_v3.md` | Current architecture and development history |
| `develop_subscreencontrol.md` | Rear display power control reverse-engineering findings |
| `develop.md` | Original MVP development notes |
| `xiaomi_17pro_subscreeninfo.md` | Device exploration and display enumeration data |

## License

Educational and personal use. Use at your own risk.
