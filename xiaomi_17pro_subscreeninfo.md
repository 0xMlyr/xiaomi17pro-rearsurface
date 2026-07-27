# Xiaomi 17 Pro 背屏 (SubScreen) 探索记录

## 设备信息

| 项目 | 值 |
|------|-----|
| 型号 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| Android 版本 | SDK 36 (Android 16 Baklava) |
| Root 方案 | KernelSU |
| ADB Serial | ffe270c8 |

---

## 一、Display 枚举结果

通过 `DisplayManager.getDisplays()` 稳定枚举到 2 个 Display：

### Display #0 (主屏)
| 属性 | 值 |
|------|-----|
| ID | 0 |
| 名称 | 内置屏幕 |
| 分辨率 | 1220 × 2656 |
| 密度 | 520 dpi (density=3.25) |
| 状态 | ON |
| 原始 hex | 0x4083 |
| 解码 flags | SUPPORTS_PROTECTED_BUFFERS(1), SECURE(2), TRUSTED(128), ROTATES_WITH_CONTENT(16384) |
| 刷新率 | 60 Hz (支持 24/30/45/60/90/120) |
| 旋转 | 0 |

### Display #1 (背屏)
| 属性 | 值 |
|------|-----|
| ID | 1 |
| 名称 | 内置屏幕 |
| 分辨率 | 904 × 572 |
| 密度 | 450 dpi (density=2.8125) |
| 状态 | OFF (熄灭时) / ON (亮起时) |
| 原始 hex | 0x418B |
| 解码 flags | SUPPORTS_PROTECTED_BUFFERS(1), SECURE(2), PRESENTATION(8), TRUSTED(128), OWN_DISPLAY_GROUP(256), ROTATES_WITH_CONTENT(16384) |
| 刷新率 | 60 Hz |
| 旋转 | 0 |

**事实**：无论背屏处于亮或灭状态，`getDisplays()` 均能枚举到 Display #1，其 `isValid()` 始终返回 true。

### Display Flag 常量定义 (来自 `android.view.Display.java`)

| Flag 名称 | 值 (hex) | 值 (dec) |
|-----------|----------|----------|
| FLAG_SUPPORTS_PROTECTED_BUFFERS | 0x0001 | 1 |
| FLAG_SECURE | 0x0002 | 2 |
| FLAG_PRIVATE | 0x0004 | 4 |
| FLAG_PRESENTATION | 0x0008 | 8 |
| FLAG_ROUND | 0x0010 | 16 |
| FLAG_CAN_SHOW_WITH_INSECURE_KEYGUARD | 0x0020 | 32 |
| FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS | 0x0040 | 64 |
| FLAG_TRUSTED | 0x0080 | 128 |
| FLAG_OWN_DISPLAY_GROUP | 0x0100 | 256 |
| FLAG_ALWAYS_UNLOCKED | 0x0200 | 512 |
| FLAG_TOUCH_FEEDBACK_DISABLED | 0x0400 | 1024 |
| FLAG_OWN_FOCUS | 0x0800 | 2048 |
| FLAG_STEAL_TOP_FOCUS_DISABLED | 0x1000 | 4096 |
| FLAG_REAR | 0x2000 | 8192 |
| FLAG_ROTATES_WITH_CONTENT | 0x4000 | 16384 |

**注意**：`FLAG_REAR = 8192 (0x2000)` 在 Android 16 中被原生定义，但 Display #1 的 flags (0x418B) 未设置该位——表明 Xiaomi 17 Pro 的背屏未使用该标准 flag。

---

## 二、背屏持有者：com.xiaomi.subscreencenter

通过 `adb shell dumpsys window windows`（adb 端拥有 DUMP 权限，非 App 端）发现 Display #1 上有以下窗口：

### 窗口列表（Display #1）

| 窗口名 | 类型 | Z-Order | 尺寸/位置 | package |
|--------|------|---------|-----------|---------|
| SubScreenGestureHome | MAGNIFICATION_OVERLAY (2027) | 281000 | 904×84, 底部 | com.xiaomi.subscreencenter |
| SubScreenGestureBack | MAGNIFICATION_OVERLAY (2027) | 281000 | 62×572, 右侧 | com.xiaomi.subscreencenter |
| SubScreenLauncher | BASE_APPLICATION (2) | 21000 | 904×572 全屏 | com.xiaomi.subscreencenter |

### SubScreenLauncher 活动属性
- Activity: `com.xiaomi.subscreencenter/.SubScreenLauncher`
- APK 位置: `/product/app/subscreencenter/subscreencenter.apk`
- UID: 10216 (u0a216)
- Intent: `android.intent.action.MAIN` + `android.intent.category.SECONDARY_HOME`
- Activity type: **home**（Display #1 的 Home Activity）
- 状态: 始终为 **ResumedActivity**（不论背屏亮灭）

### 进程持久性验证

- `adb shell am force-stop com.xiaomi.subscreencenter` 执行后，进程 PID 未变，Activity 仍为 Resumed 状态
- 用户在 Sense（系统冻结工具）中冻结该包后：(a) 进程消失；(b) 双击背屏无反应

### 背屏 AOD 休眠令牌

在 `android.view.IWindowManager`（Framework Binder 接口）的第 48 行定义了：
```java
void acquireRearAodSleepToken(int displayId) throws RemoteException;
```
对应 Binder 交易码为 TRANSACTION_acquireRearAodSleepToken = 191。这是 Xiaomi 添加的自定义 AIDL 方法。

### 背屏识别机制

反编译 `com.android.server.wm.DisplayWindowSettings` (services.jar) 第 190 行：
```java
boolean isHomeSupportedLocked(DisplayContent dc) {
    if (dc.getDisplayId() == 0
        || ActivityTaskManagerServiceStub.get().isSubScreenSupport(dc.getDisplayId())) {
        return true;
    }
    ...
}
```
该方法判定 Display #1 支持 Home Activity，因为 `isSubScreenSupport(1)` 返回 true。

---

## 三、内容绘制尝试及结果

### 尝试 1：Presentation API (TYPE_PRESENTATION = 2037)

**方法**：创建 `Presentation` 子类，通过 `Presentation.show()` 在 Display #1 上显示自定义布局。

**结果**：抛出 `BadTokenException`

```
android.view.WindowManager$BadTokenException:
  Unable to add window -- permission denied for window type 2037
```

即使 subscreencenter 被冻结、背屏 State=ON（用户双击唤醒），错误完全相同。

### 尝试 2：ActivityOptions.setLaunchDisplayId()

**方法**：创建 `SubScreenActivity`，通过 `ActivityOptions.makeBasic().setLaunchDisplayId(1)` 在背屏启动。

**结果**：`startActivity()` 调用未抛出异常，但 Activity 并未实际创建在 Display #1 上（dumpsys 中未出现）。

### 冻结 subscreencenter 后的状态

用户通过 Sense 冻结 `com.xiaomi.subscreencenter` 后：
- Display #1 仍然被 `DisplayManager.getDisplays()` 枚举到
- Display #1 State 为 **OFF**，`isValid()` = true
- 双击背屏无任何反应
- 上述两种绘制方法的结果与冻结前相同（均失败）

---

## 四、逆向分析：完整调用链路

以下信息均来自 jadx 对从设备拉取的 framework 和 services 的反编译结果。

### 4.1 Client 端链路 (framework.jar → `android.view.*`)

```
Presentation.show()
  └─ ViewRootImpl.setView():1730
       mWindowSession.addToDisplayAsUser(
           mWindow, mWindowAttributes, hostVisibility,
           mDisplay.getDisplayId(),  // = 1 (背屏)
           userId,
           requestedVisibleTypes,
           inputChannel,
           mTempInsets, mTempControls,
           attachedFrame, compatScale
       )
       └─ [Binder IPC → system_server] 返回 int res
            └─ res < 0 → switch 处理:
                 case -8:
                   ViewRootImpl.java:1808
                   throw BadTokenException("... permission denied for window type " + type)
```

**WMS 返回的错误码定义**（`WindowManagerGlobal.java` 第 59 行）：
```java
public static final int ADD_PERMISSION_DENIED = -8;
```

### 4.2 Server 端链路 (services.jar → `com.android.server.wm.*`)

WMS 的 `addWindow(Session, IWindow, LayoutParams, ...)` 方法在 services.jar 中为 2835 条指令，jadx 反编译该**方法体失败**。但其调用的辅助方法和 Xiaomi 扩展被成功反编译：

**`addWindowInner()`**（WindowManagerService.java 第 1347 行）：成功反编译。该方法在 addWindow 完成权限校验后被调用，负责处理窗口的 Display 归属、输入焦点、Insets 等。其中第 1469 行对 Presentation 的处理：
```java
if (res3 >= 0 && r4.isPresentation()) {
    this.mPresentationController.onPresentationAdded(r4, uid);
}
```
表明若权限校验通过，会注册 Presentation 到 PresentationController。

**`unprivilegedAppCanCreateTokenWith()`**（WindowManagerService.java 第 1475 行）：检查了窗口类型 1-99、2011、2013、2031、2032、2035。TYPE_PRESENTATION (2037) **不在**此拒绝列表中，说明 2037 的拒绝来自另一个独立检查。

### 4.3 Xiaomi 扩展接口 (services.jar → `com.android.server.wm.WindowManagerServiceStub`)

该接口定义在 services.jar 中，是一个 default 方法接口。关键方法：

| 方法签名 | 行号 | 功能 |
|----------|------|------|
| `boolean addWindowBegin(int callingPid, int callingUid, LayoutParams attrs)` | 78 | addWindow 入口拦截。返回 true 即拒绝窗口。默认返回 false。 |
| `boolean hasPermission(String pkg, int type, int displayId, int callingPid)` | 491 | 针对特定 display + window type 的权限检查。默认返回 true。 |
| `void acquireRearAodSleepToken(RootWindowContainer root, int displayId)` | 482 | 获取背屏 AOD 休眠令牌 |
| `void releaseRearAodSleepToken(RootWindowContainer root, int displayId)` | 485 | 释放背屏 AOD 休眠令牌 |

**实现类加载机制**：`WindowManagerServiceStub` 标注了 `@MiuiStubHead(manifestName=..., classPath=...)`，运行时通过 `MiuiStubRegistry` → `PathClassLoader.addDexPath()` 从外部 jar 动态加载实现类。该实现类不在 `services.jar` 或 `framework.jar` 中，因此 jadx 未能反编译其具体逻辑。

### 4.4 MiuiStub 注册机制 (framework.jar → `com.miui.base.*`)

`MiuiStubUtil.getInstance(Class)` (MiuiStubUtil.java:25)：
```java
T t = (T) MiuiStubRegistry.get(cls);
if (t != null) return t;
T t2 = (T) createDefaultImpl(cls);  // 无实现类时创建 Proxy，所有 boolean 方法返回 false
MiuiStubRegistry.registerSingleton(cls, t2);
return t2;
```

`MiuiStubRegistry` 维护两个注册表：
- `sManifestStubs`：从外部 jar 的 manifest 类中加载
- `sRegisteredStubs`：运行时通过 `registerSingleton` 动态注册

---

## 五、权限与 Root 环境

- KernelSU 已授予 HelloApp (`com.example.helloapp`) root 权限
- 在 App 内通过 `Runtime.exec("su -c <cmd>")` 可执行 root 命令（已验证：`which su` 返回有效路径）
- **adb shell 端无法使用 su**（报 "inaccessible or not found"）——KernelSU 的 su 仅对授权 App 可见

---

## 六、构建环境

| 项目 | 值 |
|------|-----|
| 项目路径 | `C:\Users\Ramitd\Documents\AndroidStudioProjects\HelloApp` |
| Gradle | 9.5.0 |
| AGP | 9.3.1 |
| JDK | C:\Program Files\Java\jdk-16.0.1 |
| 编译命令 | `$env:JAVA_HOME = "..."; .\gradlew.bat installDebug` |

---

## 七、反编译信息

### 已反编译的文件

| 源文件 | 大小 | 反编译状态 |
|--------|------|-----------|
| `/system/framework/framework.jar` | 49MB | 成功 (7742 类，25 错误) |
| `/system/framework/services.jar` | 34MB | 部分 (4141 类，98% 完成时超时) |
| `/system/framework/arm64/boot-miui-framework.vdex` | 108KB | 失败，缺少 boot classpath 依赖 |
| `/system/framework/arm64/boot-xiaomi-framework.vdex` | 11KB | 失败，同上 |
| `/product/app/subscreencenter/subscreencenter.apk` | 18MB | 未反编译 |

### 未反编译成功的部分

- WMS `addWindow()` 方法体 (2835 条指令，jadx 无法处理)
- MiuiStub 实现类（位于外部动态加载的 jar 中）

---

## 八、WMS addWindow 未能反编译的原因

jadx 报告的 `addWindow` 方法状态：
```
Method dump skipped, instruction units count: 2835
Method not decompiled
```

AOSP 中 `addWindow` 是 WMS 最大的单个方法，负责窗口合法性验证的全部逻辑（权限检查、Token 验证、类型限制、Display 可用性等）。2835 条指令超出 jadx 默认复杂度上限。加 `--show-bad-code` 参数后仍未解出。

---

## 九、LSPosed Hook 相关事实

### 已知 Hook 目标 (WindowManagerServiceStub default 方法)

`addWindowBegin(int callingPid, int callingUid, WindowManager.LayoutParams attrs)` 在 WMS.addWindow 入口处被调用。若返回 `true`，WMS 返回 `-8 (ADD_PERMISSION_DENIED)`，导致 ViewRootImpl 抛出 BadTokenException。

该方法的默认实现（interface default method）返回 `false`（放行）。存在外部实现类覆盖该方法返回 `true` 以实现对非系统 App 在 Display #1 上的拦截。

### LSPosed Hook 策略

1. Hook 对象：实现 `WindowManagerServiceStub` 接口的类中的 `addWindowBegin` 方法
2. Hook 进程：system_server
3. 行为：`beforeHookedMethod` 中 `param.setResult(false)` 强制放行
4. 实现类定位：通过 `MiuiStubRegistry` 反射查找，或遍历 system_server ClassLoader 中 implements `WindowManagerServiceStub` 的类
