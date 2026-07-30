# ThemeManager 背屏亮度控制 — 反编译源码分析报告

> **来源:** `com.android.thememanager` v10.8.7.6 (compileSdk 36)  
> **反编译:** C:\Users\Ramitd\...\Decompile File\com_android_thememanager\decompiled\  
> **仅陈述可被源码验证的客观事实，不做揣测。**

---

## 一、架构总览

ThemeManager 通过**三层架构**独立控制背屏亮度，与主屏亮度系统完全分离：

```
┌─ Layer 3: AppFunction (AI/语音/自动化) ─────────────────────┐
│  RearScreenBrightnessGetterFunction   → GetUncategorizedDeviceState  │
│  RearScreenBrightnessSetterFunction   → SetDeviceStateItem           │
│  RearScreenBrightnessMetadataFunction → GetDeviceStateMetadata       │
│  (均委托给 RearScreenBrightnessIpcHelper)                             │
├─ Layer 2: IPC 层 (原始 Binder 事务) ─────────────────────────┤
│  BrightnessController / RearScreenBrightnessIpcHelper               │
│  interfaceToken: "android.view.android.hardware.display.IDisplayManager" │
│  transact(16777200~16777214) → IBinder (ServiceManager.getService("display")) │
├─ Layer 1: UI 层 (设置菜单) ───────────────────────────────────┤
│  BacklitBrightnessController ("subscreen_brightness" 入口)          │
│  → RearScreenSettingActivity → BrightnessController + SeekBar       │
└──────────────────────────────────────────────────────────────┘
```

---

## 二、Binder IPC — 核心控制通道

### 2.1 关键常量 (`BrightnessController.java:28-53`)

```java
// 接口描述符 (非 AOSP 标准字符串)
public static final String f55483h = "android.view.android.hardware.display.IDisplayManager";

// Binder 事务码 (非公开 SDK)
public static final int f55481cdj  = 16777202;  // GET  当前亮度
public static final int f55485ki   = 16777200;  // SET  亮度
public static final int f55488t8r  = 16777201;  // SET  亮度（Slider 拖动时实时跟随）
public static final int f55482fn3e = 16777214;  // RESET 自动亮度短模型
```

> 注意: `interfaceToken` 字符串中出现了 `"android.view.android.hardware.display.IDisplayManager"`，这是 jadx 对混淆代码的还原结果，也可能是真正的接口名（Android 标准接口为 `android.hardware.display.IDisplayManager`，不带 `android.view.` 前缀）。这里不做修正，保留 jadx 输出原样。

### 2.2 获取当前亮度 (`BrightnessController.java:307-334`)

```java
public final void ld6() {                              // getCurrentBrightness
    Parcel parcelObtain = Parcel.obtain();
    Parcel parcelObtain2 = Parcel.obtain();
    try {
        parcelObtain.writeInterfaceToken(f55483h);      // 写接口令牌
        parcelObtain.writeInt(1);                       // displayId = 1 (背屏)
        IBinder iBinder = this.f55492k;
        if (iBinder != null) {
            iBinder.transact(16777202, parcelObtain, parcelObtain2, 0);
        }
        float[] fArr = new float[4];                    // 返回 4 个 float
        parcelObtain2.readFloatArray(fArr);
        this.f55498s = fArr[2];                         // [2] = targetBrightnessPercent
        this.f55501y = fArr[3];                         // [3] = currentBrightnessPercent
    } catch (Exception e) { /* log */ }
    finally {
        parcelObtain.recycle();
        parcelObtain2.recycle();
    }
}
```

**关键事实:**
- Binder 调用 `transact(16777202, ...)` 返回 **4 个 float 值**
- `fArr[2]` = 目标亮度百分比, `fArr[3]` = 当前亮度百分比
- Parcel 写入顺序: `interfaceToken` → `int(1)` = displayId

### 2.3 设置亮度 (`BrightnessController.java:341-356`)

```java
public final void t8r(float f, int i2) {               // setBrightness
    Parcel parcelObtain = Parcel.obtain();
    try {
        parcelObtain.writeInterfaceToken(f55483h);      // 写接口令牌
        parcelObtain.writeInt(1);                       // displayId = 1
        parcelObtain.writeFloat(f);                     // brightness 0.0~1.0
        IBinder iBinder = this.f55492k;
        if (iBinder != null) {
            iBinder.transact(i2, parcelObtain, null, 0);
            // i2 = 16777200 (普通 SET) 或 16777201 (Tracking SET)
        }
    } catch (Exception e) { /* log */ }
    finally { parcelObtain.recycle(); }
}
```

**关键事实:**
- Parcel 写入顺序: `interfaceToken` → `int(displayId=1)` → `float(brightness)`
- `reply` 传 `null` —— 不关心返回值
- Transaction code 区分 SET (16777200) 和 SET_TRACKING (16777201)：Tracking 用于 Slider 拖动中实时跟随

### 2.4 重置自动亮度 (`BrightnessController.java:206-226`)

```java
private final void h() {                               // resetAutoBrightness
    Parcel parcelObtain = Parcel.obtain();
    Parcel parcelObtain2 = Parcel.obtain();
    try {
        parcelObtain.writeInterfaceToken(f55483h);
        parcelObtain.writeInt(1);
        IBinder iBinder = this.f55492k;
        if (iBinder != null) {
            iBinder.transact(16777214, parcelObtain, parcelObtain2, 0);
        }
    } catch (Exception e) { /* log */ }
    finally {
        parcelObtain2.recycle();
        parcelObtain.recycle();
    }
}
```

调用时机: 用户关闭自动亮度时 → `BrightnessController.fn3e(false)` (line 258) → 调用 `h()`。

### 2.5 获取 DisplayService Binder (`RearScreenBrightnessIpcHelper.java:54-62`)

```java
@Nullable
public final IBinder getDisplayServiceBinder() {
    try {
        return (IBinder) ThemeReflectUtils.f7l8(
            ThemeReflectUtils.g(
                ThemeReflectUtils.k("android.os.ServiceManager"),
                "getService", String.class),
            null, "display");
    } catch (Exception e) {
        Log.e(TAG, "getDisplayServiceBinder error: " + e);
        return null;
    }
}
```

通过反射调用 `ServiceManager.getService("display")` 获取 Binder。AppFunction 层（Setter/Getter）共用这个 Helper 类，与 UI 层的 `BrightnessController` 共享同一套 IPC 事务码。

---

## 三、三个可控参数

### 3.1 参数清单

| 参数 | AppFunction Key | Settings Key | 类型 | 默认值 | 存储位置 |
|---|---|---|---|---|---|
| 亮度值 | `rear_screen_brightness` | (无, 仅 Binder) | float 0.0~1.0 | — | DisplayManager (Binder) |
| 自动亮度 | `rear_screen_auto_brightness` | `sub_display_screen_brightness_mode` | boolean (1/0) | 1 (开) | Settings.SECURE |
| 阳光模式 | `rear_screen_sunlight_mode` | `sub_display_sunlight_mode` | boolean (1/0) | 0 (关) | Settings.SECURE |

### 3.2 SettingKey 枚举 (`SettingKey.java`)

```java
REAR_SCREEN_AUTO_BRIGHTNESS_MODE   // key = "sub_display_screen_brightness_mode", type = SECURE
REAR_SCREEN_SUNLIGHT_MODE          // key = "sub_display_sunlight_mode", type = SECURE
REAR_SCREEN_THREE_GESTURE_DOWN     // key = "backscreen_three_gesture_down", type = GLOBAL
REAR_SCREEN_SHELL_STYLE_SWITCH     // key = "backscreen_shell_style_switch", type = GLOBAL
REAR_SCREEN_SHELL_STYLE            // key = "backscreen_shell_style", type = GLOBAL
REAR_SCREEN_AOD_IS_OPEN            // type = SECURE
REAR_SCREEN_AOD_MODE_USER_SET      // key = "rear_aod_mode_user_set", type = SECURE
SUBSCREEN_AOD_AUTO_OFF_ENABLE      // key = "subscreen_aod_auto_off_enable", type = SECURE
```

### 3.3 AppFunction 常量 (`RearScreenBrightnessConstants.java`)

```java
ITEM_BRIGHTNESS      = "rear_screen_brightness";       // 中文名: "背屏亮度"
ITEM_AUTO_BRIGHTNESS = "rear_screen_auto_brightness";  // 中文名: "自动调整亮度"
ITEM_SUNLIGHT_MODE   = "rear_screen_sunlight_mode";    // 中文名: "阳光模式"
```

### 3.4 设置入口 Key (`BacklitBrightnessController.java`)

```java
private static final String f55538i = "subscreen_brightness";  // 设置菜单标识
// 标题: R.string.rear_screen_brightness_adjustment (中文: "背屏亮度调节")
// 图标: R.drawable.rear_screen_setting_item_brightness
// 优先级: 30
```

---

## 四、Display 识别

### 4.1 硬编码 displayId = 1 (`BrightnessController.java:148-153`)

```java
public void onDisplayChanged(int i2) {
    Logger.i("rear:BrightnessController",
        "onDisplayChanged: start... displayId = " + i2
        + " , isAutoBrightnessEnabled = " + this.f55496q
        + " , isSunlightModeEnabled = " + this.f55494n
        + " , mIsTracking = " + this.f55491g);
    if (i2 != 1 || this.f55491g) {
        return;   // 仅处理 displayId == 1 (背屏)
    }
    sendEmptyMessage(10086);   // 触发布局刷新
}
```

### 4.2 系统属性 (`DeviceHelper.java`)

```java
SystemProperties.getInt("persist.sys.secondary_builtin_display_id", -1);
```

用途: 在 Display 工具方法中判断某个 `Display` 是否为副屏（通过比较 `display.getDisplayId() == 上述属性值`）。

---

## 五、Slider UI 交互逻辑

`BrightnessController` 内部持有 `SeekBar.OnSeekBarChangeListener` (lines 164-203):

- **`onStartTrackingTouch`**: 标记 `mIsTracking = true` → 后续的 `onProgressChanged` 使用 `transact(16777201)`（Tracking 模式）
- **`onProgressChanged`**: 若 `mIsTracking` → SET_TRACKING (16777201); 否则 → SET (16777200)
- **`onStopTrackingTouch`**: `mIsTracking = false` → 最后一次调用 SET (16777200) 落盘

此设计避免拖动 Slider 时每个中间值都触发持久的亮度写入（Tracking 模式可能是非持久、仅用于预览的写操作）。

---

## 六、自动亮度 ↔ 阳光模式联动逻辑

源码 (`BrightnessController.java:252-264`):

```java
public final void fn3e(boolean z) {        // updateAutoBrightnessEnabled
    this.f55496q = z;                       // 更新本地状态
    if (!z) {                               // 关闭自动亮度时
        h();                                 //   → 重置自动亮度短模型 (transact 16777214)
    }
    SettingManager.f54276k.k().q(z);       // 持久化到 Settings.SECURE
}
```

**阳光模式的 AppFunction 提示 (`RearScreenBrightnessGetterFunction.java:47`)**:
> "Currently unavailable because auto-brightness is enabled. Disable auto-brightness first to toggle sunlight mode."

这说明阳光模式仅在自动亮度关闭时可用。但源码中 `zurt()` (sunlight toggle) 并非强制检查此前提——它由 UI 层 (`RearScreenSettingAdapter`) 自行控制 enabled/disabled 状态。

---

## 七、AppFunction — AI/语音/自动化集成

ThemeManager 向 Android AppFunctionService 注册了三个函数，支持通过系统 AI 助手或自动化工具控制背屏亮度。

### 7.1 Getter — 获取状态

源码: `RearScreenBrightnessGetterFunction.java:112-119`

```java
public final DeviceStateResponse buildCurrentStateResponse() {
    float currentBrightnessPercent = RearScreenBrightnessIpcHelper.INSTANCE
        .getCurrentBrightnessPercent(ipcHelper.getDisplayServiceBinder());
    // 自动亮度: SettingManager.k().k() → 读 sub_display_screen_brightness_mode
    // 阳光模式: SettingManager.k().toq() → 读 sub_display_sunlight_mode
}
```

返回的 `DeviceStateResponse` 包含三个 `DeviceStateItem`（亮度、自动亮度、阳光模式）。

### 7.2 Setter — 设置值

源码: `RearScreenBrightnessSetterFunction.java:79-91` — 根据 key hash 路由:

```java
int iHashCode = qVar.hashCode();
if (qVar.equals("rear_screen_brightness"))       → setBrightness(strQ);
if (qVar.equals("rear_screen_auto_brightness"))   → setAutoBrightness(strQ);
if (qVar.equals("rear_screen_sunlight_mode"))     → setSunlightMode(strQ);
```

`setBrightness` (line 123-138): 校验 float 0.0~1.0 → `RearScreenBrightnessIpcHelper.setBrightnessPercent()` → `transact(16777200)`。  
`setAutoBrightness` (line 107-120): 写 Settings → 若关闭则 `resetAutoBrightnessShortModel()` (transact(16777214))。  
`setSunlightMode` (line 141-150): 仅写 Settings.SECURE，无 Binder 调用。

### 7.3 全局描述文本 (`RearScreenBrightnessGetterFunction.java:38`)

```java
"These settings control the REAR SCREEN (背屏/外屏/副屏) brightness, NOT the main screen. 
They are provided by the ThemeManager app (主题壁纸), not by com.android.settings."
```

---

## 八、displayId=1 的硬编码验证

| 文件 | 行号 | 代码 | 用途 |
|---|---|---|---|
| `BrightnessController.java` | 35, 346 | `writeInt(1)` | Binder 调用的 displayId 参数 |
| `BrightnessController.java` | 150 | `if (i2 != 1) return` | DisplayListener 过滤 |
| `RearScreenBrightnessIpcHelper.java` | 36, 95 | `writeInt(1)` | AppFunction 层 Binder 调用的 displayId 参数 |

三次出现均为硬编码 `1`，未从系统属性动态读取。这意味着如果副屏 displayId 不是 1，亮度控制代码将失效。

---

## 九、我们能复用什么

### 9.1 可直接在我们的 `SubscreenHook` (system_server 上下文) 中复现

```java
// 获取 DisplayManager Binder
IBinder displayService = ServiceManager.getService("display");

// 设置背屏亮度 (0.0~1.0)
Parcel data = Parcel.obtain();
data.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
data.writeInt(1);      // displayId
data.writeFloat(0.5f); // brightness
displayService.transact(16777200, data, null, 0);
data.recycle();

// 获取背屏亮度 (返回 4 个 float)
Parcel data2 = Parcel.obtain();
Parcel reply = Parcel.obtain();
data2.writeInterfaceToken("android.view.android.hardware.display.IDisplayManager");
data2.writeInt(1);
displayService.transact(16777202, data2, reply, 0);
float[] result = new float[4];
reply.readFloatArray(result);
float currentBrightness = result[3];  // [3] = 当前亮度百分比
// [2] = 目标亮度百分比
data2.recycle();
reply.recycle();
```

### 9.2 可复用的 Settings 操作

- 读取自动亮度: `Settings.Secure.getInt(cr, "sub_display_screen_brightness_mode", 1)`
- 读取阳光模式: `Settings.Secure.getInt(cr, "sub_display_sunlight_mode", 0)`

### 9.3 不建议复用的部分

- **ThemeManager 的 `ThemeReflectUtils`** — 私有工具类，建议用 XposedHelpers 替代
- **AppFunction 调用链** — 需要完整 AppFunctionService 框架，仅在系统级场景有意义
- **多层 Kotlin 协程包装** — 复杂度高，逻辑已在 IPC Helper 中直接暴露

---

## 十、明确不知道、且无法从源码中获知的内容

| 未知项 | 备注 |
|---|---|
| `transact(16777200~16777214)` 的服务端实现 | 实现在 `DisplayManagerService` 中，非 ThemeManager 代码范畴 |
| 返回 4 个 float 中的 `[0]` 和 `[1]` 含义 | 源码仅用了 `[2]` 和 `[3]`，`[0][1]` 触达不到 |
| 接口令牌 `"android.view.android.hardware.display.IDisplayManager"` 是否为 jadx 反混淆错误 | 比起标准 `android.hardware.display.IDisplayManager` 多了 `android.view.` 前缀 |
| `PackageUtils.kja0()` 的设备判定条件 | 方法体被 jadx 简化为空/null，无法确定具体条件是 `persist.sys.multi_display_type` 还是其他 |
| 自动亮度短模型 (short model) 的具体算法 | 仅在 RESET 操作中出现，参数在 DisplayManagerService 中 |
| 阳光模式的硬件实现 | Settings 中仅存布尔标记，实际硬件行为在 HAL 层 |
| `transact(16777200)` vs `transact(16777201)` 在服务端的精确区别 | 从命名推测定点 vs 实时，但未验证服务端行为差异 |
