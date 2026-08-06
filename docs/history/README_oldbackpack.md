# Xiaomi 17 Pro Sub-Screen Dashboard

> **⚠️ 状态标记（2026-08-06）**：本文为早期（HelloApp 时期）README 存档，与当前 `README.md` 完全不同。文中包名/架构为历史状态，仅 `addWindowBegin` 权限绕过 Hook 链结论仍有效。

An LSPosed-based module that unlocks the Xiaomi 17 Pro's rear sub-screen for third‑party content rendering via standard Android Presentation API.

## Overview

The Xiaomi 17 Pro features a secondary display (904×572, 450 dpi) on the back of the device. By default, only Xiaomi's proprietary `com.xiaomi.subscreencenter` app can render content on this display — any third‑party app attempting to use `Presentation.show()` receives a `BadTokenException: permission denied for window type 2037`.

This project bypasses that restriction by hooking into `system_server` through LSPosed, specifically targeting Xiaomi's `WindowManagerServiceStub` vendor extension that enforces the display access check.

## Device & Environment

| Item | Value |
|---|---|
| Device | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| OS | Android 16 (SDK 36) / HyperOS 3.0.315.0 |
| Root | KernelSU |
| LSPosed | Activated (minVersion 93) |
| Main Display | 1220×2656, 520 dpi |
| Rear Display | 904×572, 450 dpi |
| Rear Display ID | 1 |
| Rear Display Flags | `0x418B` (PRESENTATION, TRUSTED, SECURE, etc.) |

## Architecture

The project is a **single APK, dual‑purpose** application:

```
┌───────────────────────────────────────────────────┐
│                   HelloApp APK                     │
│                                                    │
│  ┌──────────────────────┐ ┌──────────────────────┐ │
│  │   App UI (MainActivity)│ │ LSPosed Module       │ │
│  │   · Display enumeration│ │ (SubscreenHook)      │ │
│  │   · Presentation draw  │ │ · Hook addWindowBegin│ │
│  │   · DisplayListener    │ │ · Hook hasPermission │ │
│  │   · Debug log viewer   │ │                      │ │
│  └──────────────────────┘ └──────────────────────┘ │
│                                                    │
│  ┌──────────────────────┐                          │
│  │ RearDisplayPresentation│  Renders on rear screen│
│  └──────────────────────┘                          │
└───────────────────────────────────────────────────┘
```

### Hook Chain

```
Presentation.show()
  └─ ViewRootImpl.setView() [line 1730]
       └─ mWindowSession.addToDisplayAsUser(displayId=1, type=2037)
            └─ [Binder IPC → system_server]
                 └─ WMS.addWindow()
                      └─ WindowManagerServiceStub.addWindowBegin(pid, uid, attrs)
                           └─ [HOOKED] returns false → permission check bypassed
                                └─ WMS returns ADD_OKAY (0)
                                     └─ Presentation displayed successfully
```

Without the hook, Xiaomi's `addWindowBegin` implementation returns `true` for non‑system apps targeting the rear display, causing WMS to return `ADD_PERMISSION_DENIED (-8)` and triggering a `BadTokenException` on the client side.

## Prerequisites

- **Xiaomi 17 Pro** with KernelSU root
- **LSPosed** framework installed and activated
- JDK 11
- Android SDK 36

## Build & Install

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-16.0.1"
.\gradlew.bat clean installDebug
```

### LSPosed Activation

1. Install the APK on the device
2. Open LSPosed Manager
3. Find the HelloApp module → enable it
4. Set scope to **System Framework (android / system_server)**
5. **Reboot the device** (full restart required)

## Usage

1. Launch the app — a red banner at the top shows the build timestamp to confirm the installed version
2. Tap **尝试绘制** (Try Draw)
3. Double‑tap the rear screen to wake it — you should see the "HelloApp" green text on a black background
4. A `DisplayListener` monitors the rear screen state and re‑creates the Presentation on state changes (e.g., when the user double‑taps to wake)

## Project Structure

```
repo/
├── LSPound Module/HelloApp/    ← Android project source
│   └── app/src/main/java/com/example/helloapp/
│       ├── MainActivity.java           ← App UI + Display enumeration + Presentation logic
│       ├── RearDisplayPresentation.java ← Presentation subclass for rear display
│       └── SubscreenHook.java          ← LSPosed hook implementation
├── Decompile File/              ← Reverse engineering artifacts
│   ├── jar/                     ← framework.jar, services.jar, subscreencenter.apk
│   └── decompiled/              ← jadx decompilation output
├── develop.md                   ← Detailed development documentation
└── xiaomi_17pro_subscreeninfo.md ← Rear display exploration & reverse engineering notes
```

## Key Files

| File | Purpose |
|---|---|
| `SubscreenHook.java` | Hooks `WindowManagerServiceStub.addWindowBegin` and `hasPermission` in system_server |
| `MainActivity.java` | Enumerates displays, manages Presentation lifecycle, provides debug UI |
| `RearDisplayPresentation.java` | Simple `Presentation` subclass — inflates `presentation_rear.xml` |
| `assets/xposed_init` | Declares `com.example.helloapp.SubscreenHook` as the module entry point |
| `res/values/arrays.xml` | Declares LSPosed scope: `android` (system_server) |

## Reverse Engineering Findings

The `WindowManagerServiceStub` is a Xiaomi vendor extension in `services.jar`. It defines:

| Method | Line | Behavior |
|---|---|---|
| `addWindowBegin(pid, uid, attrs)` | 78 | Intercepts `WMS.addWindow()`. Returns `true` to reject the window. Default implementation returns `false`. |
| `hasPermission(pkg, type, displayId, pid)` | 491 | Per‑display, per‑type permission check. Default returns `true`. |

The actual implementation class is loaded at runtime via `@MiuiStubHead` → `MiuiStubRegistry` → `PathClassLoader.addDexPath()` from an external JAR not present in `services.jar`, so its exact logic was not decompiled — but the behavioral evidence confirms it blocks `TYPE_PRESENTATION` (2037) windows on Display #1 from non‑system apps.

The rear display holder is `com.xiaomi.subscreencenter/.SubScreenLauncher`, registered as `SECONDARY_HOME`. The display itself does **not** set Android 16's native `FLAG_REAR (0x2000)`.

## Debugging

| Target | Command / Location |
|---|---|
| App logs | `adb logcat -s RearDisplay_Debug:D` |
| Hook logs | LSPosed Manager → Logs → search `[!!!!!!]` |
| File fallback log | `adb shell cat /data/local/tmp/helloapp_hook.log` |

## License

This project is for educational and personal use. Use at your own risk.
