# SubDashboard v4 — 背屏完全控制 + 架构分离

> **⚠️ 状态标记（2026-08-06）**：本文架构分离结论为当前架构基础；但文中包名/广播均为 v9.4 更名前的旧命名（`top.mlyr.subscreencenter` → 现 `top.mlyr.rearsurface`）。亮度 Binder 事务码 16777200/01/02/14 与畸形接口令牌仍有效（见 `docs/ref/REFERENCE.md`）。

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
│        ├─ WAKE / SLEEP (唤醒/息屏)               │
│        ├─ BRIGHTNESS (背屏亮度 0.0~1.0)          │
│        └─ AUTO_BRIGHTNESS (自动亮度开关)          │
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
│     ├─ [Sleep] [Wake] → sendBroadcast            │
│     ├─ [Keep Awake] → 直接控制 window flag       │
│     ├─ [Brightness Slider 0~1] → broadcast       │
│     └─ [Auto Brightness] → broadcast              │
└─────────────────────────────────────────────────┘
```

**迭代方式**：App 层 `installDebug` + `am force-stop; am start`，无需碰 LSPosed。

## 背屏控制能力

| 权力 | 实现 | 层级 |
|---|---|---|
| **唤醒** | `PMS$BinderService.wakeUpWithDisplayId(1)` | PMS 顶层 |
| **息屏** | `PMS$BinderService.goToSleepWithDisplayId(1)` | PMS 顶层 |
| **防息屏** | `FLAG_KEEP_SCREEN_ON` | Window 层 |
| **亮度调节** | `ServiceManager.getService("display")` → `transact(16777200)` | DisplayManager Binder |
| **自动亮度开关** | `Settings.Secure.sub_display_screen_brightness_mode` + `transact(16777214)` | Settings + Binder |

## 唤醒/息屏

通过反射访问 PMS 的 `mBinderService` 调用两个 Xiaomi 自定义方法：

```java
// 唤醒
wakeUpWithDisplayId(uptimeMillis, 5, "android.policy:KEY", "subscreen", 1)

// 息屏 (仅 Display #1, 主屏不受影响)
goToSleepWithDisplayId(1, uptimeMillis, 5, 0)
```

## 防息屏行为

```
FLAG_KEEP_SCREEN_ON 行为:
  超时自动息屏    → 阻止 ✓
  goToSleepWithDisplayId() → 正常执行
  电源键锁屏      → 正常执行
```

符合 AOSP 设计哲学——挡策略不挡用户意图。

## 背屏亮度调节

### 官方实现（ThemeManager 反编译来源）

官方 ThemeManager APK（`com.android.thememanager`）通过原始 Binder IPC 直连 DisplayManager 服务控制背屏亮度。实现类为 `com.rearScreen.receiver.BrightnessController`。

#### Binder 接口

```
接口令牌:  android.view.android.hardware.display.IDisplayManager
Binder 名: "display" (ServiceManager.getService)
```

> 注意：接口令牌字符串与标准 AOSP 的 `android.hardware.display.IDisplayManager` 不一致，多了 `android.view.` 前缀。经实测，标准 AOSP 令牌会触发 `SecurityException: Binder invocation to an incorrect interface`，只有上述带前缀的令牌能通过 Binder 校验。结论来自日志验证：使用标准令牌时 `transact` 抛出 SecurityException，使用带前缀令牌时 `transact` 返回 true。

#### 事务码

| 事务码 | 常量名 (反编译) | 用途 | 日志验证 |
|---|---|---|---|
| `16777200` | `f55485ki` | SET — 设置亮度（落盘） | 松手时触发 |
| `16777201` | `f55488t8r` | SET_TRACKING — 滑块拖动中实时跟随 | 拖动中持续触发 |
| `16777202` | `f55481cdj` | GET — 获取亮度，返回 4 个 float | 源码路径存在，未经日志验证 |
| `16777214` | `f55482fn3e` | RESET_AUTO — 重置自动亮度短模型 | 源码路径存在，未经日志验证 |

> 日志验证来源：在 ThemeManager 进程内 hook `BrightnessController.t8r(float, int)` 抓取第二个参数。拖动滑块时参数为 `16777201`，松手时为 `16777200`。

#### SET 的 Parcel 写入格式（反编译源码 `BrightnessController.t8r`）

```java
parcelObtain.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
parcelObtain.writeInt(1);       // 参数 1，反编译推断为 displayId
parcelObtain.writeFloat(f);     // brightness: 0.0 ~ 1.0
iBinder.transact(transactCode, parcelObtain, null, 0);
```

#### GET 的 Parcel 读取格式（反编译源码 `BrightnessController.ld6`）

```java
parcelObtain.writeInterfaceToken(token);
parcelObtain.writeInt(1);
iBinder.transact(16777202, parcelObtain, reply, 0);
float[] fArr = new float[4];
reply.readFloatArray(fArr);
// fArr[2] = targetBrightnessPercent  (目标亮度百分比)
// fArr[3] = currentBrightnessPercent (当前亮度百分比)
// fArr[0] 与 fArr[1] 含义未在源码中体现
```

#### 值域（日志验证）

通过 LSPosed hook `BrightnessController.cdj(float)` 和 `BrightnessController.t8r(float, int)` 抓取官方亮度滑块的完整数据流：

```
滑块最小: cdj(0.0)          t8r(brightness=0.0)
滑块最大: cdj(1.0)          t8r(brightness=1.0)
```

**结论：官方亮度值为 0.0~1.0 的归一化浮点数。** 真正的 PWM 占空比映射由 DisplayManagerService 服务端内部处理，不在 ThemeManager 代码范畴内。

#### 自动亮度

反编译源码 `BrightnessController.fn3e(boolean)`：

```java
// 关闭自动亮度时
if (!enable) {
    transact(16777214);  // 重置自动亮度短模型
}
Settings.Secure.putInt("sub_display_screen_brightness_mode", enable ? 1 : 0);
```

自动亮度开关同时操作 Binder（仅在关闭时清理短模型）和 Settings.Secure（`sub_display_screen_brightness_mode`，1=启用，0=关闭）。

> 实测日志验证：`fn3e(true)` 和 `fn3e(false)` 在开关自动亮度时正常触发，参数与预期一致。

### 我们的实现

#### 亮度设置（`SubscreenHook.setRearBrightness`）

完全复现官方 Binder 调用链：

```java
IBinder display = ServiceManager.getService("display");
Parcel data = Parcel.obtain();
data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
data.writeInt(1);
data.writeFloat(value);  // 0.0 ~ 1.0
display.transact(16777200, data, null, 0);
data.recycle();
```

由 `MainActivity` 的 Slider（`0~1`, 步长 `0.01`, 默认 `0.5`）触发 `BRIGHTNESS` 广播，`SubscreenHook` 中 `system_server` 上下文执行 Binder 调用。

> 注：调用需在 `system_server` 的 UID 1000 上下文中执行。普通 APK 进程无法通过 `ServiceManager.getService("display")` 获取该 Binder（SecurityException）。`SubscreenHook` 的 `BroadcastReceiver` 动态注册在 system_server 进程内，天然满足此要求。

#### 自动亮度开关

```java
Settings.Secure.putInt("sub_display_screen_brightness_mode", enable ? 1 : 0);
if (!enable) {
    // 调用 transact(16777214) 重置自动亮度短模型
    display.transact(16777214, data, null, 0);
}
```

`MainActivity` 提供 `MaterialSwitch`，默认 `true`。关闭自动亮度后手动 Slider 才能生效，与官方行为一致。由 `SubscreenHook` 在 system_server 上下文中写 Settings.Secure（UID 1000 不受权限限制）。

#### 通信方式

| 广播 Action | extra | 方向 |
|---|---|---|
| `top.mlyr.subscreen.BRIGHTNESS` | `value` (float 0.0~1.0) | APK → system_server |
| `top.mlyr.subscreen.AUTO_BRIGHTNESS` | `enable` (boolean) | APK → system_server |

## 安全性

| 机制 | 说明 |
|---|---|
| 窗口准入 | `hasPermission` 仅对 `top.mlyr.subscreencenter` 放行 |
| 最小注入 | LSPosed 仅 Hook system_server（scope: `android`），不介入 com.miui.home |
| Binder 隔离 | 亮度控制需 system_server 上下文，APK 侧无法直接调用 |

## 构建

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
adb reboot
```

首次安装后 LSPosed scope 勾选 `android`，重启。后续 App 层迭代 `installDebug` + `am force-stop top.mlyr.subscreencenter; am start`。
