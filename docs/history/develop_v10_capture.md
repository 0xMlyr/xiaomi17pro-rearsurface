# RearSurface v10 — 主屏捕获链路 Phase 0 探索记录（QR 镜像功能地基）

> **⚠️ 状态标记（2026-08-06）**：本文为 Phase 0 探索记录，其"截图落盘走 App 外存"通道（`CAPTURE_RESULT` + 文件写入）已被 v10.1+ 的 **`QR_START`/`QR_FRAME`/`QR_STOP` + JPEG 广播**协议取代；扫描器门控（解锁即扫、无包白名单）与 `scheduleSyncScanner` 锁安全结论仍有效。QR 协议现状见 `docs/ref/REFERENCE.md`。

> 日期：2026-08-06
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 (SDK 36) / HyperOS 3.0.315.0，KernelSU + LSPosed
> 目标：v10「主屏二维码/条码自动镜像到背屏」的前置探索。本文记录两条已验证的通路（主屏焦点感知 + secure 内容捕获），以及 Phase 1 落地实现方案与全部踩坑。
> 本文为只写模式记录，后续以当前代码为准。

---

## 一、成果总览（已实机验证）

| 能力 | 状态 | 关键手段 |
|---|---|---|
| 主屏（Display 0）焦点/前台窗口感知 | ✅ 通过 | `DisplayContentStubImpl.focusChangedLw` + `BaseMiuiPhoneWindowManager.onDefaultDisplayFocusChangedLw` 双源 + 2s 轮询兜底 |
| secure 内容（FLAG_SECURE 付款码页）捕获 | ✅ 通过 | `DisplayManagerInternal.systemScreenshot` / `android.window.ScreenCapture.captureDisplay(DisplayCaptureArgs)` 均非黑出图 |
| 区域（sourceCrop 横带）回读 | ✅ 通过 | `ScreenCapture.DisplayCaptureArgs.Builder.setSourceCrop` 可用 |
| 截图落盘 | ✅ 通过 | system_server 捕获 → JPEG 下采样 → 广播 → App 写入自身外部目录 → `adb pull`（`/data/local/tmp` 被 SELinux 挡死，见踩坑） |
| 微信付款码（secure=1）实拍 | ✅ 非黑 | 亮色页 luma≈185 / std≈77；暗色页 luma≈20 / std≈29 |
| 支付宝付款码实拍 | ✅ 可捕获 | `AlipayLogin` 通用宿主窗口内，无独立 focus 事件（fragment 切换） |

---

## 二、焦点感知通路（Phase 0 已实现）

### 2.1 关键结论：`onFocusedWindowChanged` 是背屏专用，不能用于主屏

反编译确认 `MiuiSubscreenDoubleTapGesture.onFocusedWindowChanged(WindowState old, WindowState new)` 的确切签名存在，但它经由 `MiuiSubScreenMultiFingerGestureManager.onFocusedWindowChanged(int displayId, ...)` 静态入口转发，且 **`displayId != 1` 直接 return**（背屏专用）。跟踪主屏焦点必须用下面的两个入口。

### 2.2 主屏焦点统一入口（反编译确认存在）

| Hook 点 | 签名 | 特性 |
|---|---|---|
| `com.android.server.wm.DisplayContentStubImpl#focusChangedLw`（主源） | `(int displayId, WindowState focus, WindowState oldFocus, DisplayContent)` | 所有 display 触发，display 0 走完整逻辑；直接给 old/new + DisplayContent |
| `com.android.server.policy.BaseMiuiPhoneWindowManager#onDefaultDisplayFocusChangedLw`（备用源） | `(WindowManagerPolicy.WindowState newFocus)` | 仅默认屏 |

### 2.3 WindowState 可提取信息（全部反射调用）

- `getOwningPackage()` → 前台包名（如 `com.tencent.mm`）
- `getWindowTag()` → 窗口标签，Activity 窗口形如 `pkg/全限定Activity`（如 `com.tencent.mm/com.tencent.mm.framework.app.UIPageFragmentActivity`）
- `getUid()` / `getPid()`
- 反射字段 `mAttrs` → `WindowManager.LayoutParams`：`.type`（2=APP，2004=KEYGUARD，2019=IME…）、`.flags`（`FLAG_SECURE=0x2` 可直接判 secure）
- `getInputMiuiFlags()` → MIUI 私有输入 flags

### 2.4 实测验证（日志样例）

微信「我→收付款→付款码」瞬间，`focusChangedLw` 连续输出 3 条（~420ms 内）：
```
[FG] display=0 source=focusChangedLw pkg=com.tencent.mm win=.../MallIndexUIv2 uid=10369 type=1 secure=0
[FG] display=0 source=focusChangedLw pkg=com.tencent.mm win=.../WalletOfflineEntranceUI uid=10369 type=1 secure=0
[FG] display=0 source=focusChangedLw pkg=com.tencent.mm win=.../UIPageFragmentActivity uid=10369 type=1 secure=1  ← 付款码页 FLAG_SECURE
```
支付宝进「向商家付款」**没有**新 focus 事件（`AlipayLogin` 是 fragment 宿主，页面在窗口内切换）——这是「包级门控 + 内容识别」而非「组件级白名单」的直接依据。

### 2.5 锁安全

`focusChangedLw` 在 WMS 全局锁内执行：只做廉价反射读取 + 内联 `Log.i`；`XposedBridge.log`（可能触 LSPosed binder）投递到主 looper 延后。禁止在锁内发广播（见 v9.3 死锁教训）。

---

## 三、secure 内容捕获通路（Phase 0 已实现）

### 3.1 为什么普通截屏会黑：FLAG_SECURE 两层机制

1. SurfaceFlinger 层：带 `FLAG_SECURE` 的窗口 surface 被标记 `secure=true`，无 `CAPTURE_SECURE_LAYERS` 权限的捕获者收到纯黑。
2. Java/WMS 层：系统截图流程再按 `WindowState.isSecure()` 叠黑块。

**我们不需要学 HyperCeiler 全局禁用**——只需从 system_server（uid 1000）用「显式允许 secure 层」的规范 API 定向捕获，不动任何全局开关。

### 3.2 两条已验证的规范捕获路径

**路径 A：`DisplayManagerInternal.systemScreenshot(int)`**（最简，全屏）
```java
// 内部实现（反编译 DisplayManagerService.systemScreenshotInternal）：
new ScreenCapture.DisplayCaptureArgs.Builder(token)
    .setSize(naturalWidth, naturalHeight)
    .setCaptureSecureLayers(true)   // ← 关键：显式包含 secure 层
    .setAllowProtected(true)        // ← 允许受保护(DRM)内容
    .build()
```
调用链：`LocalServices.getService(DisplayManagerInternal)` → `callMethod(internal, "systemScreenshot", 0)` → `ScreenshotHardwareBuffer` → `getHardwareBuffer()` → `Bitmap.wrapHardwareBuffer`.

**路径 B：`android.window.ScreenCapture.captureDisplay(DisplayCaptureArgs)`**（支持区域裁剪）
```java
Object builder = builderCls.getConstructor(IBinder.class).newInstance(token);
XposedHelpers.callMethod(builder, "setSize", w, h);
XposedHelpers.callMethod(builder, "setSourceCrop", sourceCrop);      // 可选区域
XposedHelpers.callMethod(builder, "setCaptureSecureLayers", true);
XposedHelpers.callMethod(builder, "setAllowProtected", true);
Object args = XposedHelpers.callMethod(builder, "build");
Object buf = XposedHelpers.callStaticMethod(scCls, "captureDisplay", args);
```

### 3.3 关键类型与包名（本 ROM 实测，易错点）

| 项 | 正确值 | 错误示范 |
|---|---|---|
| `DisplayManagerInternal` | **`android.hardware.display.DisplayManagerInternal`**（framework 类） | `com.android.server.display.DisplayManagerInternal` ❌（包名错→ClassNotFoundError） |
| `ScreenCapture` | **`android.window.ScreenCapture`** | `android.view.ScreenCapture` ❌ |
| `Builder` | `android.window.ScreenCapture$DisplayCaptureArgs$Builder`，构造 `Builder(IBinder)` | — |
| `LocalServices` | `com.android.server.LocalServices.getService(Class)` | — |
| `DisplayContent.getDisplayToken()` | **本 ROM 不存在**（NoSuchMethodError） | 反编译 DisplayContent 无该方法 |
| `SurfaceControl.captureDisplay` 重载 | **本 ROM 无匹配的 7/13 参静态重载** | 曾据此写过，全 FAIL |
| `DisplayManagerService.getDisplayToken(int)` | 存在（private，反射可调） | — |

### 3.4 DMS 实例的三种获取方式（按序尝试）

1. `LocalServices.getService(DisplayManagerInternal.class)` → 反射读 `this$0` 字段取 DMS 外层实例
2. **`installDmsCaptureHook`**：hook `DisplayManagerService#getDisplayToken(int)`（private，after）→ `param.thisObject` 即 DMS（复刻 WMS 捕获模式，开机即触发，最可靠）
3. （废弃）`WindowManagerService.getInstance()` 等

### 3.5 区域几何（band）

- `sourceCrop = Rect(0, h*0.25, w, h*0.25 + h*0.55)`，即 **全宽 × 纵向 25%~80% 中央横带**
- 实测：微信付款码的二维码恰在带内居中；上方条码触及带上边界（仍可识别）→ **Phase 1 建议把上边界放宽到 ~20%**
- 输出尺寸 = `w × bandH`（全分辨率，未下采样）

### 3.6 截图落盘：SELinux 决定了必须走 App

`/data/local/tmp` 即使 `chmod 777` 也写不进——**`chmod` 只改 DAC，SELinux 策略禁止 `system_server` 域写 `shell_data_file` 类型**。sdcard FUSE 直写亦不可靠。可靠方案（已实机验证）：

```
system_server: Bitmap → 下采样(max 800px) → JPEG q85 → byte[]
             → 广播 top.mlyr.rearsurface.CAPTURE_RESULT (extra: jpeg, name)
App(SubScreenService): 接收 → 写 getExternalFilesDir(null)
             → /storage/emulated/0/Android/data/top.mlyr.rearsurface/files/rearsurface_cap_<name>.jpg
adb: adb pull 该路径
```
此通道正是 Phase 1 正式功能的 IPC 管道。

---

## 四、已实现代码位置（当前工作区）

`RearSurface/app/src/main/java/top/mlyr/rearsurface/hook/SystemServiceHook.java`：
- `installForegroundFocusWatcher` / `installPwmFocusWatcher` / `ensureFgPoller` / `pollForegroundFocus` / `reportFgFocus` / `extractWindowInfo` / `fgKey` / `fgTypeLabel`（焦点感知）
- `installDmsCaptureHook` / `resolveDisplayManagerInternal` / `resolveDmsInstance` / `resolveDisplayToken` / `resolveDisplayBounds` / `resolveDisplayContent0` / `resolveWmsInstance`（实例与 token 解析）
- `systemScreenshotBitmap` / `screenCaptureViaArgs` / `finishCapture` / `savePngBestPath` / `pushCaptureToApp` / `lumaStats`（捕获与落盘）
- 命令接收器新增 `TEST_CAPTURE`（sender 守卫：仅 system/shell）

`RearSurface/app/src/main/java/top/mlyr/rearsurface/SubScreenService.java`：
- `captureResultReceiver`：写 JPEG 到 `getExternalFilesDir(null)`，`onCreate` 注册 / `onDestroy` 注销

新增 HookStatus tag：`fg_watcher_focus` / `fg_watcher_pwm` / `dms_capture`。

---

## 五、测试协议（TEST_CAPTURE 广播）

```
adb shell am broadcast -a top.mlyr.rearsurface.TEST_CAPTURE --ei <uid> --ei <crop> --ei <mode> --es name <name>
```
- `uid`：兼容保留（mode=0 现按 captureSecureLayers(true) 恒开，不再作为开关）
- `crop`：0=全屏，1=中央横带
- `mode`：1=`systemScreenshot`；0=`ScreenCapture(DisplayCaptureArgs)`
- `name`：文件名后缀（决定 `rearsurface_cap_<name>.jpg`）

拉图：`adb pull /storage/emulated/0/Android/data/top.mlyr.rearsurface/files/rearsurface_cap_<name>.jpg`
判黑：CAP 行 `luma≈0 且 std≈0` = 纯黑；付款码页非黑（亮色 luma≈185，暗色 luma≈20 但 std 大）。

---

## 六、踩坑与纪律（重要）

1. **改 `SystemServiceHook.java` 必须完全重启**，否则 system_server 跑旧 dex——判断是否新版：CAP 行格式（新版 `file=/storage/...` 或 `file=APP(...)`，旧版 `file=FAIL(FileNotFoundException)`）。
2. **诊断消息别共用 catch**：两个 `Class.forName` 共用一个 catch 会互相吞异常误导定位；每条失败独立打点，且带上 `类名: 消息`。
3. **统一 `XposedHelpers.findClass(name, sysCl)`**，别用裸 `Class.forName`（调用者 classloader 语义不清）。
4. **`XposedHelpers.newInstance` 不在 xposed-api-stubs 中**，用 `clazz.getConstructor(...).newInstance(...)` 代替。
5. **写反射前先翻 `Decompile File` 核对类/方法/包名**——本 ROM 与 AOSP 差异不小（DisplayContent.getDisplayToken 缺失、ScreenCapture 在 android.window、SurfaceControl.captureDisplay 重载缺失）。
6. **锁内禁止广播**（WMS/PMS 锁上下文），`XposedBridge.log` 也要投递到主 looper。

---

## 七、稳定性分析（回答「大厂更新会不会全崩」）

| 依赖 | 稳定性 | 角色 |
|---|---|---|
| 包名（com.tencent.mm / AlipayGphone…） | 极高（近乎永久） | 白名单门控 |
| 内容识别（zxing，后续抉择） | 不依赖具体 App | 最终裁决 |
| 焦点钩子 / secure 捕获（系统层） | 高（仅 Android/MIUI 大版本变） | 触发与捕获，已有双源+重试+轮询兜底 |
| **Activity 组件名** | **低**（混淆/重构可改） | **仅日志/诊断，绝不作为触发决策** |

设计原则：**正确性不依赖易变目标**。承重墙只有两根——稳定包名 + 通用内容识别。组件名即使每次更新全变，功能依旧完好。

---

## 八、Phase 1 落地实现方案（设计定案）

```
[system_server]
前台包 ∈ 白名单 ∧ 未锁屏
  → Capturer Thread @ 0.5fps
      跳过信号(MediaSession 归属包==前台包 / 通话中) → skip    [可选硬化]
      ScreenCapture.captureDisplay(sourceCrop=中央横带, captureSecureLayers=true)
        → 带内预检（1D 条码扫 + QR finder pattern，宽松判定）
            未命中 → 保持低频
            命中   → 全屏捕获 → 精确定位码区+静区 → JPEG → 广播 App
                    → 状态机 QrMirrorPage（背屏显示）→ 1fps 刷新 → 无码 N 帧退出
App 退出白名单包 / 锁屏 → 停止循环 + 收起背屏镜像
```

要点：
- **包级门控 + 内容识别决策**（不是组件白名单）——微信付款码页是通用 `UIPageFragmentActivity`，支付宝付款码在 `AlipayLogin` 内 fragment 切换，两者都无法用组件名定位
- **低频 0.5fps 横带**：readback 量 ≈ 全屏 45%，GPU/CPU 开销可忽略
- **MediaSession 归属包判断**（`getActiveSessions()`）精准掐掉「抖音/微信刷视频」场景，不误伤「后台音乐 + 打开付款码」
- **命中才全屏**：预检宽松（假阳性代价 = 一次全屏捕获+解码失败，错误方向保守）
- 背屏显示：QrMirrorPage 作为 ServicePage，`ServiceRequest` 进状态机；退出/锁屏自动收起
- 动态码刷新：镜像态 1fps 全屏→裁剪更新，无码 N 帧自动退回低频

后续待抉择：识别库（ZXing core 纯 Java vs OpenCV wechat_qrcode）、横带几何微调（上边界 25%→20% 容纳微信条码）、设置项（白名单/开关/增益）。
