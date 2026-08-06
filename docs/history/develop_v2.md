# SubDashboard v2 — 寄生架构开发文档

> **⚠️ 状态标记（2026-08-06）**：本文描述的"寄生 com.miui.home 进程"架构在 v4 架构分离时已废弃，当前为独立 APK + LSPosed Hook 分离架构。"硬件触控激活依赖窗口附着"的发现仍有效。

## 环境信息

| 项目 | 值 |
|---|---|
| 设备型号 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| Android 版本 | 16 (SDK 36, HyperOS 3.0.315.0) |
| Root 方案 | KernelSU |
| LSPosed | minVersion 93 |
| 背屏分辨率 | 904 × 572 px, 450 dpi |
| 主屏分辨率 | 1220 × 2656 px, 520 dpi |
| 包名 | `top.mlyr.subscreen` |
| 编译命令 | `$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"; .\gradlew.bat installDebug` |

---

## 一、v2 架构概览

### 核心突破：从"独立 App"到"寄生模块"

v1 阶段 SubDashboard 是一个独立 Launcher App + LSPosed Module 的双用途 APK。要求 App 前台/后台运行才能保持背屏窗口存活，HyprOS 杀进程后双击背屏无响应。

v2 彻底放弃独立 App 进程，改为将 Presentation 寄生在 `com.miui.home`（小米桌面启动器）进程内。`com.miui.home` 是 `android:persistent="true"` 的系统进程，永不销毁。Presentation 的 View 层级借用桌面的 `ViewRootImpl` 渲染管线，无需额外守护。

### 进程关系

```
APK: top.mlyr.subscreen (无 Activity，纯 LSPosed Module)
│
├── SubscreenHook   → system_server  (开机常驻)
│   └── Hook WindowManagerServiceStub
│       ├── addWindowBegin()  → TYPE_PRESENTATION 放行
│       └── hasPermission()   → Display #1 授权
│
└── DesktopHook     → com.miui.home  (开机常驻, persistent)
    └── Hook Application.onCreate
        └── 2s 延迟 → 查找 Display #1 → 创建 RearPresentation
            └── 纯 Java UI: 时间 + 标签
            └── 长按切换颜色 (触控验证)
```

---

## 二、文件结构

```
app/src/main/
├── AndroidManifest.xml                  (LSPosed 元数据，无 Activity)
├── assets/xposed_init                   (双入口声明)
│
├── java/top/mlyr/subscreen/
│   ├── SubscreenHook.java               (system_server: 权限绕过, 90行)
│   └── DesktopHook.java                 (com.miui.home: Presentation 寄生, 119行)
│
└── res/
    └── values/
        ├── arrays.xml                   (scope: android + com.miui.home)
        ├── strings.xml                  (app_name: SubDashboard)
        └── themes.xml                   (基础主题)
```

---

## 三、关键代码

### 3.1 SubscreenHook.java — 权限绕过

注入 `system_server`，Hook Xiaomi 的 `WindowManagerServiceStub` 实现类。

**addWindowBegin(pid, uid, attrs)**:
```
if type != 2037 → 不干预
反射读 mDisplayId (尽力) → displayId <= 0 || == 1 → setResult(false)
否则 → 不干预
```

**hasPermission(pkg, type, displayId, pid)**:
```
if type != 2037 || displayId != 1 → 不干预
否则 → setResult(true)
```

两个 Hook 均严格最小过滤。`addWindowBegin` 做入口放行，`hasPermission` 做精确守门。异常全静默吞，不影响 system_server。

### 3.2 DesktopHook.java — 寄生渲染

注入 `com.miui.home` 进程，在其 `Application.onCreate` 执行后 2 秒：

1. 获取 `DisplayManager` → 枚举 Display → 找到 `DisplayId != 0` 的背屏
2. 创建 `Presentation`（纯 Java 构建 UI，无 XML）
3. `setContentView()` + `show()` → 背屏显示

**为什么寄生 com.miui.home**:

- `android:persistent="true"` — 系统唯一永不杀的 App 进程之一
- 拥有完整 ViewRootImpl — 可以创建真实的 Window 和 View 层级
- 进程 crash 仅桌面闪一下自动重启，不影响系统框架
- 零额外守护开销

**触控验证**:

长按时间文字 → 触发 `OnLongClickListener` → 颜色在红色/白色间切换。证明寄生窗口可以完整响应触摸事件。

---

## 四、v1 → v2 的关键发现

### 4.1 WindowManagerServiceStub 两条独立校验路径

最开始我们只 Hook 了 `addWindowBegin`，Presentation 仍然失败。日志显示 `addWindowBegin BYPASS` 已触发但 BadTokenException 依旧抛出。验证了 `hasPermission` 是独立于 `addWindowBegin` 的第二道权限检查。

### 4.2 硬件触控激活取决于窗口附着

当 Display #1 上没有任何窗口时，Xiaomi 的触控驱动/电源 HAL 会关闭该 Display 的触控硬件。这是 v2 前"App 不在后台 → 双击无反应"的根因。`SubScreenCenter` 的 `MAGNIFICATION_OVERLAY`（手势覆盖层）专门负责保持触控激活。寄生到 `com.miui.home` 后，Presentation 窗口稳定附着，触控始终有效。

### 4.3 常规保活手段在 HyperOS 下无效

尝试过的方案：
- ForegroundService + 通知 → HyperOS 仍杀
- BootReceiver 自启 → 未启动过的 App 处于 stopped 状态，收不到广播
- `requestTraversal` 劫持 `am start` 每 1s 拉起 → 硬件触控已关所以 `requestTraversal` 根本不会为 Display #1 触发
- KernelSU 模块 → module.prop CRLF 解析器崩溃

最终寄生方案是唯一有效的路径。

---

## 五、审计结论

| 组件 | 注入进程 | 风险等级 | 过滤精度 |
|---|---|---|---|
| SubscreenHook | system_server | 低 | type==2037 + displayId==1 精确匹配 |
| DesktopHook | com.miui.home | 低 | application onCreate 钩子，2s 延迟，纯 UI 无逻辑副作用 |

| 文件 | 状态 |
|---|---|
| xposed_init | 双入口正确 |
| arrays.xml | android + com.miui.home |
| AndroidManifest.xml | 纯 LSPosed 模块，无 Activity |
| build.gradle.kts | 零冗余依赖，仅 xposed-api-stubs compileOnly |

**致命问题: 无。**
