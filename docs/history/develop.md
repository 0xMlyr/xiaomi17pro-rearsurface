# HelloApp — Xiaomi 17 Pro 背屏开发 MVP

> **⚠️ 状态标记（2026-08-06）**：本文为 v1 MVP 历史记录，包名 `com.example.helloapp` 已废弃。其中 `addWindowBegin`/`hasPermission` 权限绕过结论仍有效（当前实现见 `docs/ref/REFERENCE.md`）。

## 环境信息

| 项目 | 值 |
|------|-----|
| 设备型号 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| 制造商 | Xiaomi |
| Android 版本 | 16 (SDK 36, release BP2A.250605.031.A3) |
| MIUI/HyperOS | V816 (OS3.0.315.0.WBLCNXM) |
| 构建指纹 | Xiaomi/pandora/pandora:16/BP2A.250605.031.A3/OS3.0.315.0.WBLCNXM:user/release-keys |
| Root 方案 | KernelSU |
| LSPosed | 已激活 (minVersion 93) |
| 背屏分辨率 | 904 × 572 px, 450 dpi |
| 主屏分辨率 | 1220 × 2656 px, 520 dpi |

## 项目信息

| 项目 | 值 |
|------|-----|
| 包名 | com.example.helloapp |
| 项目路径 | `C:\Users\Ramitd\Documents\AndroidStudioProjects\HelloApp` |
| Gradle | 9.5.0 |
| AGP | 9.3.1 |
| JDK | C:\Program Files\Java\jdk-16.0.1 |
| compileSdk / targetSdk | 36 |
| minSdk | 26 |
| 编译命令 | `$env:JAVA_HOME = "C:\Program Files\Java\jdk-16.0.1"; .\gradlew.bat clean installDebug` |

---

## 一、架构概览

HelloApp 是一个**单体 APK 双用途**项目：既是用户可见的 Android App，又是 LSPosed 模块。通过 LSPosed 注入 system_server 进程，Hook Xiaomi 的 `WindowManagerServiceStub.addWindowBegin` 方法，绕过 Android 16 对非系统 App 在 `FLAG_TRUSTED` 二级 Display 上创建 `TYPE_PRESENTATION` 窗口的限制。

```
┌─────────────────────────────────────────────────────┐
│                  HelloApp APK                        │
│                                                      │
│  ┌─────────────────────┐  ┌────────────────────────┐ │
│  │   App UI (MainActivity)│  │ LSPosed Module       │ │
│  │   - Display 枚举       │  │ (SubscreenHook)      │ │
│  │   - Presentation 绘制   │  │ - Hook addWindowBegin│ │
│  │   - DisplayListener   │  │ - Hook hasPermission │ │
│  │   - 日志看板           │  │                      │ │
│  └─────────────────────┘  └────────────────────────┘ │
│                                                      │
│  ┌─────────────────────┐                             │
│  │ RearDisplayPresentation│ 背屏内容 (黑底绿字)       │
│  └─────────────────────┘                             │
└─────────────────────────────────────────────────────┘
```

### Hook 链路

```
App: Presentation.show()
  └─ ViewRootImpl.setView():1730
       └─ mWindowSession.addToDisplayAsUser(..., displayId=1, type=2037)
            └─ Binder IPC → system_server
                 └─ WMS.addWindow()
                      └─ WindowManagerServiceStub.addWindowBegin(pid, uid, attrs)
                           └─ [HOOKED] → return false  ← 原逻辑返回 true 时即 -8 拒绝
                                └─ WMS 返回 0 (ADD_OKAY)
                                     └─ Presentation 成功显示
```

---

## 二、文件结构

```
HelloApp/
├── build.gradle.kts                         (Project-level)
├── gradle.properties                        (JVM 8GB, parallel=true, caching=false)
├── settings.gradle.kts
├── gradle/
│   └── libs.versions.toml                   (Version catalog)
│
├── app/
│   ├── build.gradle.kts                     (App module)
│   ├── libs/
│   │   └── xposed-api-stubs.jar             (compileOnly, 不打入 APK)
│   │
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/
│       │   └── xposed_init                  (Hook 入口类声明)
│       │
│       ├── java/com/example/helloapp/
│       │   ├── MainActivity.java            (App UI + Display 枚举 + Presentation)
│       │   ├── RearDisplayPresentation.java (背屏 Presentation 子类)
│       │   └── SubscreenHook.java           (LSPosed Hook 逻辑)
│       │
│       └── res/
│           ├── layout/
│           │   ├── activity_main.xml        (主屏 UI: 构建时间横幅 + 日志区 + 按钮)
│           │   └── presentation_rear.xml    (背屏 UI: 黑底绿字)
│           └── values/
│               ├── arrays.xml               (LSPosed scope: android)
│               ├── colors.xml
│               ├── strings.xml
│               └── themes.xml
```

---

## 三、关键代码

### 3.1 AndroidManifest.xml — LSPosed 声明

```xml
<application ...>
    <!-- LSPosed Module 元数据 -->
    <meta-data android:name="xposedmodule" android:value="true" />
    <meta-data android:name="xposeddescription"
        android:value="HelloApp - Bypasses WM TYPE_PRESENTATION permission on secondary display." />
    <meta-data android:name="xposedminversion" android:value="93" />
    <meta-data android:name="xposedscope" android:resource="@array/xposed_scope" />

    <activity android:name=".MainActivity" android:exported="true">
        <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent-filter>
    </activity>
</application>
```

`assets/xposed_init`:
```
com.example.helloapp.SubscreenHook
```

`res/values/arrays.xml`:
```xml
<string-array name="xposed_scope">
    <item>android</item>  <!-- system_server -->
</string-array>
```

### 3.2 build.gradle.kts — Xposed API compileOnly

```kotlin
android {
    namespace = "com.example.helloapp"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "com.example.helloapp"
        minSdk = 26; targetSdk = 36
        buildConfigField("long", "BUILD_TIMESTAMP", "${System.currentTimeMillis()}L")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    compileOnly(files("libs/xposed-api-stubs.jar"))  // Xposed API 桩，compile only
    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    // ...
}
```

**注意**：`xposed-api-stubs.jar` 包含 `de.robv.android.xposed.*` 接口/类的桩实现，仅用于编译期类型检查。该 JAR **不打包进 APK**，避免与 LSPosed 运行时提供的真实 Xposed API 类冲突。

### 3.3 SubscreenHook.java — LSPosed Hook 核心

```java
public class SubscreenHook implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) return;  // 仅 hook system_server

        // Step 1: 找到 Xiaomi 的 WindowManagerServiceStub 实现
        Class<?> stubIface = XposedHelpers.findClass(
            "com.android.server.wm.WindowManagerServiceStub", lpparam.classLoader);
        Object stubInstance = XposedHelpers.callStaticMethod(stubIface, "get");
        Class<?> implClass = stubInstance.getClass();

        // Step 2: Hook addWindowBegin — 始终返回 false（不拒绝）
        XposedHelpers.findAndHookMethod(implClass, "addWindowBegin",
            int.class, int.class, WindowManager.LayoutParams.class,
            new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(false);
                }
            });

        // Step 3: Hook hasPermission — 始终返回 true（放行）
        XposedHelpers.findAndHookMethod(implClass, "hasPermission",
            String.class, int.class, int.class, int.class,
            new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(true);
                }
            });
    }
}
```

**Hook 机制**：
- `addWindowBegin(pid, uid, attrs)` — WMS `addWindow()` 入口处的 Xiaomi 自定义拦截器。默认返回 `false`（放行），Xiaomi 的实现类覆盖了它，当窗口类型为 `TYPE_PRESENTATION`(2037) 且目标 Display 为标记了 `FLAG_TRUSTED` 的非主屏时返回 `true`，导致 WMS 返回 `ADD_PERMISSION_DENIED(-8)`，最终触发 `BadTokenException`。Hook 后强制返回 `false`，绕过此检查。
- `hasPermission(pkg, type, displayId, pid)` — 针对特定 Display + WindowType 的权限检查。Hook 后强制返回 `true` 兜底。

### 3.4 MainActivity.java — App UI + Presentation 绘制

核心逻辑：

```java
// 枚举 Display，识别背屏
Display[] displays = displayManager.getDisplays();
for (Display d : displays) {
    if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
        rearDisplay = d;  // 找到背屏 Display #1
    }
}

// 创建 Presentation 绘制到背屏
if (rearPresentation != null) { rearPresentation.dismiss(); }
rearPresentation = new RearDisplayPresentation(this, rearDisplay);
rearPresentation.show();

// DisplayListener 监听背屏状态变化（双击唤醒时重新绘制）
displayManager.registerDisplayListener(new DisplayListener() {
    @Override
    public void onDisplayChanged(int displayId) {
        if (displayId != Display.DEFAULT_DISPLAY) {
            tryCreatePresentation(rearDisplay);
        }
    }
}, null);
```

### 3.5 RearDisplayPresentation.java

```java
public class RearDisplayPresentation extends Presentation {
    public RearDisplayPresentation(Context outerContext, Display display) {
        super(outerContext, display);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.presentation_rear);
    }
}
```

### 3.6 presentation_rear.xml — 背屏 UI

```xml
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:background="#FF000000"
    android:gravity="center"
    android:orientation="vertical">

    <TextView
        android:text="HelloApp"
        android:textColor="#FF00E676"
        android:textSize="24sp"
        android:textStyle="bold" />

    <TextView
        android:text="背屏测试\nPresentation OK"
        android:textColor="#FFFFFFFF"
        android:textSize="16sp" />
</LinearLayout>
```

---

## 四、WMS 权限逆向发现（供后续 Hook 调优参考）

### 调用链

| 层级 | 文件 | 行号 | 内容 |
|------|------|------|------|
| 错误码定义 | `WindowManagerGlobal.java` | 59 | `ADD_PERMISSION_DENIED = -8` |
| 错误抛出 | `ViewRootImpl.java` | 1808 | `case -8: throw BadTokenException("permission denied for window type")` |
| WMS IPC 调用 | `ViewRootImpl.java` | 1730 | `mWindowSession.addToDisplayAsUser(...)` |
| Xiaomi 拦截入口 | `WindowManagerServiceStub.java` | 78 | `addWindowBegin(pid, uid, attrs)` (default: return false) |
| Xiaomi 权限入口 | `WindowManagerServiceStub.java` | 491 | `hasPermission(pkg, type, displayId, pid)` (default: return true) |
| 退出方法 | `WindowManagerServiceStub.java` | 482 | `acquireRearAodSleepToken(root, displayId)` |
| 退出方法 | `WindowManagerServiceStub.java` | 485 | `releaseRearAodSleepToken(root, displayId)` |

### Display #1 Flags

0x418B = `SUPPORTS_PROTECTED_BUFFERS(1) | SECURE(2) | PRESENTATION(8) | TRUSTED(128) | OWN_DISPLAY_GROUP(256) | ROTATES_WITH_CONTENT(16384)`

Android 16 原生定义 `FLAG_REAR = 8192` (Display.java:66)，但 Xiaomi 17 Pro 的背屏未设置该 flag。

### 背屏持有者

`com.xiaomi.subscreencenter/.SubScreenLauncher`，注册为 `SECONDARY_HOME`，是 Display #1 的 Home Activity。该包在用户通过 Sense 冻结后不影响 Presentation API 绘制。

---

## 五、操作流程

### 5.1 编译安装

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-16.0.1"
.\gradlew.bat clean installDebug
```

### 5.2 LSPosed 激活

1. 安装 APK 后，打开 LSPosed Manager
2. 找到 HelloApp 模块 → 勾选启用
3. 作用域 → 勾选 **系统框架 (android / system_server)**
4. **完全重启手机**

### 5.3 验证

1. 打开 HelloApp → 顶部红底横幅显示构建时间 → 点击"尝试绘制"
2. 双击背屏唤醒 → 应看到黑底绿字 "HelloApp" + "背屏测试 Presentation OK"
3. LSPosed 日志中搜索 `[!!!!!!]` → 应看到 Step1 到 "ALL HOOKS INSTALLED" 的逐步日志

### 5.4 调试日志

- **App 日志**：`adb logcat -s RearDisplay_Debug:D`
- **Hook 日志**：LSPosed Manager → 日志页面 → 搜索 `[!!!!!!]`
- **文件兜底日志**：`adb shell cat /data/local/tmp/helloapp_hook.log`
