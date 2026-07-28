# 背屏电源控制 — 客观发现汇总

## 硬件层

| 项 | 路径/值 |
|---|---|
| 背光 sysfs | `/sys/class/backlight/panel1-backlight/` |
| brightness | system_server 可读写，范围 0–4095 |
| bl_power | system_server 只读，写被 SELinux 拦截 (EACCES)，仅 HAL 可写 |
| 光线传感器 | `tcs3760_sec_back` Ambient Light Back Sensor Wakeup，独立于主屏 |

### sysfs 目录文件清单

```
uevent, actual_brightness, bl_power, brightness, power,
device, type, scale, subsystem, max_brightness
```

---

## 电源状态机 (DisplayPowerController)

### DPC 实例信息

来自 `dumpsys display`：
```
Display 1 Power Controller:
  mDisplayId=1
  mLeadDisplayId=-1     ← 独立电源域，非附属
  mDisplayReadyLocked=true
```

### DPC 关键方法

来自反射扫描：

| 方法 | 作用 |
|---|---|
| `animateScreenStateChange(int, int, boolean)` | 显示状态过渡执行 |
| `blockScreenOff()` | 临时阻止熄屏（内部设超时自动解除） |
| `requestPowerState(...)` | 外部请求电源状态变更入口 |
| `sendUpdatePowerState()` | 触发电源状态重新评估 |
| `updatePowerState()` | 电源状态机核心逻辑 |

### 状态编码（从 Hook 日志观察）

| 值 | 含义 |
|---|---|
| 2 | ON |
| 1 | OFF / DOZE |
| 6 | 未知过渡态 |

### 关键事实

| 事实 | 证据 |
|---|---|
| **唤醒是硬件路径** | 双击背屏后无 `1→2` 日志，DPC 不参与唤醒 |
| **息屏经 DPC** | `animateScreenStateChange d1 2→1` 密集触发 |
| **解锁前强制熄屏** | 开机未解锁时 DPC 拒绝任何唤醒，即使调用 `blockScreenOff` |
| **解锁后 DPC 完全可操作** | `blockScreenOff` 等 API 正常工作 |
| **`blockScreenOff` 会过期** | 内部设超时自动解除，需周期性续期或更上层干预 |
| **周期性 pull-back 可行但危险** | 2→1 时反向调用 `(1,2,false)` 可拉回 ON，但创建了状态机振荡 → CPU 飙升 |

---

## 亮度控制

| 事实 | 证据 |
|---|---|
| sysfs `brightness` 完全可控 | system_server 读写均成功 |
| 写 `brightness=50` → 立即生效 | 已验证 |
| 自动亮度传感器独立 | `tcs3760_sec_back` 为背屏专属 |
| `Presentation.screenBrightness` 无效 | 背屏无视窗口级亮度参数 |
| 设置 APP 有亮度调节 | 走 `displayfeature` binder（对 system_server 有 SELinux 隔离） |

---

## Binder 服务地形图

### 已探测服务

| 服务名 | 可访问性 | 接口 |
|---|---|---|
| `SurfaceFlinger` | ✓ | `ISurfaceComposer`，但 `getPhysicalDisplayIds` 不存在 |
| `android.hardware.light.ILights/default` | ✓ 已连通 | AIDL stub 不在 classpath，可尝试原生 Binder transact |
| `displayfeature` | ✗ SELinux | `miui.hardware.display.IDisplayFeatureManager`，`getService` 返 null |
| `vendor.xiaomi.hardware.displayfeature_aidl.IDisplayFeature/default` | 未知 | 米系显示扩展 |
| `vendor.xiaomi.hardware.display.mihwcextension.IMiHwcExtension/default` | 未知 | HWC 扩展 |
| `vendor.qti.hardware.display.config.IDisplayConfig/default` | 未知 | QTI 显示配置 |

---

## 未解决项

| 目标 | 现状 | 可能的下一步 |
|---|---|---|
| **唤醒** | DPC 不参与唤醒，硬件路径未知 | 探索 `requestPowerState` 或 `SurfaceFlinger.setPowerMode` |
| **保活** | `blockScreenOff` 可用但需周期性续期；pull-back 可行但振荡 | Hook `updatePowerState` 阻止 state=OFF 决策；或抄官方 `IScreenStateListener` 注册方式 |
| **亮度** | sysfs `brightness` 可行但暴力绕过自动亮度 | 探索 `displayfeature` 的 `setTemporaryBrightness` 等价物；或关自动亮度后用 sysfs |

---

## 官方应用参考 (SubScreenCenter 反编译)

### 关键发现

```java
// SubScreenCenterApp.attachBaseContext():
Display display = dm.getDisplay(1);
cutout.getSafeInsetLeft();  // = 296
WindowManagerGlobal.getWindowManagerService();
registerScreenStateListener(IScreenStateListener, ...);
```

| 机制 | 作用 |
|---|---|
| `IScreenStateListener` | 注册到 WMS，接收背屏状态变更回调 |
| `ActivityOptions.setLaunchDisplayId(1)` | 在背屏启动 Activity |
| `miui.intent.action.SUB_SCREEN_ON/OFF` | 广播接收，调整 UI 状态 |
| SensorManager 33171231 | 大区域触摸传感器 |

### 官方不控制

- 背屏亮灭 → 不控制，只响应
- 背屏亮度 → 不控制，只响应自动亮度
- 硬件触控 → 不控制，只接收

官方应用是**纯内容消费者**，不参与电源/触控管理。
