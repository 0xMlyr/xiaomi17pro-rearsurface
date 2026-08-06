# RearSurface v10.3 — 二维码镜像显示管线收尾 + 健壮性补强 + P1 锁屏竞态修复

> 日期：2026-08-06
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 (SDK 36) / HyperOS 3.0.315.0，KernelSU + LSPosed
> 前置基础：`develop_v10_capture.md`（Phase 0 捕获链路）、`develop_v10_1.md`（第 7 态 + QR 链路初版）、`develop_v10_2.md`（状态机定型）
> 状态：二维码镜像功能稳定，为项目第二个实质性业务功能（背屏手势 + 二维码镜像）。**本文为只写模式记录，可能含与当前代码的偏差，以代码为准。**

---

## 〇、本版本工作总览

| 项 | 内容 |
|---|---|
| QR 裁剪精确化 | `detectQr` 仿射重建真实码区，输出格式 `QR:x,y,w,h,n` |
| QRCodePage 显示归一化 | 固定 module 渲染 / ISO 4-module 静区 / 满高布局 / 黄框移除 / 摄像头右偏移 |
| v10 健壮性补强 | WMS 锁内违规修复 / `binderDied` QR 状态复位 / 运行时状态上报 / 失败退避 |
| P1 锁屏竞态修复 | App 侧 `QR_START` 解锁门控（本任务） |
| 广播协议变更 | `QR_START` / `QR_FRAME` 携带 `modules`（版本 module 数 N） |

---

## 一、QR 裁剪精确化：`detectQr` 仿射重建

### 1.1 背景（原问题）

原始实现以 ZXing `Detector.detect()` 返回的 **3 个 finder 中心点的包围盒**为码区。finder 中心距码边缘 3.5 module，因此该包围盒只有 `(N-7)²` module，每边截掉约 3.5 module 码体 + 静区；`sendQrCrop` 的 8% pad 远不足（约 1.4~1.8 module）。结果：3 个定位回字块被切半、右下数据区被截，背屏上的码无法被扫码器解码。

### 1.2 方案：仿射重建（不用 ZXing transform）

ZXing **3.5.x 的 `DetectorResult` 已移除 `getTransform()`**（编译期验证，无法走"逆变换映射 module 四角"的路线）。屏幕捕获是（近）仿射变换，故直接用三中心点重建：

```
TL(3.5,3.5)  TR(N-3.5,3.5)  BL(3.5,N-3.5)   ← module 空间
u = (TR-TL)/(N-7)   v = (BL-TL)/(N-7)        ← 每 module 的像素向量
module (mx,my) → tl + (mx-3.5)·u + (my-3.5)·v
映射四角 (0,0)(N,0)(0,N)(N,N) → 图像空间 AABB = 真实码区
```

- `N` 取自 `res.getBits().getWidth()`（采样矩阵即 N×N）。
- TL 识别：三点中"到另外两点距离和最小"的顶点 = 直角顶点（对 ZXing 点序无关，二维码旋转 180° 亦正确）。
- 两个边向量 u/v 对 AABB 可互换（四角集合是 {-3.5, N-3.5}² 的笛卡尔积），无需区分 TR/BL。
- 静区：`pad = 4 × modulePx`（ISO 下限，modulePx = |u|）。
- 非有限值 / `bits` 缺失 → 回退"中心盒 + 8% 边距"（`n=0`）。

### 1.3 输出与传递

- 返回 `"QR:x,y,w,h,n"`（半分辨率坐标 + module 数 N）；`parseQrRect` 解析为 `int[5]`。
- `sendQrCrop` 把 `modules` 作为 extra 随 `QR_START`/`QR_FRAME` 广播发出（App 据此做显示归一化）。

---

## 二、QRCodePage 显示归一化（视觉一致 + ISO 静区）

### 2.1 迭代历程

| 阶段 | 方案 | 问题 |
|---|---|---|
| 最初 | `WRAP_CONTENT` + 原生位图 | density 0 按 160dpi → 450dpi 背屏放大约 2.81×，不同主屏截取尺寸 → 不同显示尺寸 |
| 固定盒 | `ImageView` 固定正方形 + `FIT_CENTER` | 等大，但白边（4-module 静区）随版本变化 |
| 方案甲 | 固定 module 尺寸 `(N+8)×modulePx` | 白边恒定但框不满高，黄框到上下边缘距离随 N 变化 |
| 满高+恒定白边 | 黄框满高、码固定、白边恒定（剥离裁剪静区） | 黄框被移除，最终形态见下 |

### 2.2 最终形态（无黄框）

```
白底页面 904×572
  └─ ImageView：码固定 406×406，gravity=CENTER，translationX = OFFSET_X_PX(130)
       （ISO 静区由白页四周留白提供，无界即足够 ≥4 module）
```

- **码恒 406px**：`codeBoxPx = frameInner - 2×W`，`frameInner = minDim - 2×BORDER_PX`。
- **白边恒 80px**：ISO 约束推导——满高 H 且恒定白边 W 时，`W ≥ 4×module = 4×(frameInner-2W)/N` ⇒ `W ≥ 4×frameInner/(N+8)`；对最小版本 N=21 最紧：`W = ⌈4×566/29⌉ + 2(安全) = 80`。`QUIET_SAFETY_PX` 防 int 截断踩 ISO 线。
- **模块密度随版本自然变化**（v1 大格子 / 高版本小格子）——二维码本性，布局完全一致。
- **`displayCode` 剥离静区**：从接收位图（hook 裁剪 = 码区 + 4-module 静区，`(N+8)` module）按 `N/(N+8)` 取中央码区；`modules<=0`（旧 hook / 回退路径）→ 显示整图于 `fallbackBoxPx`。
- **内存**：`codeBitmap`（剥离后）与 `latestBitmap`（整帧缓存，供重挂载）分别跟踪回收，防别名双重回收（`updateQrImage` / `onDetach` 均带 `oldFull === oldCode` 去重）。
- **偏移**：`OFFSET_X_PX = 130`（≈46dp @ 450dpi）右移避让摄像头遮挡区；纯 px，无 dp 转换，后续按效果直接改常量。

> 注意：`displayCode` 的 `N/(N+8)` 重裁依赖"hook 裁剪 = 码区 + 4-module 静区"这一跨进程契约（`QUIET_MODULES` 两端硬编码）。`sendQrCrop` 对主屏边缘的 clamp 会破坏对称性 → 码贴主屏边缘时重裁可能切码（支付码通常居中，罕见）。

---

## 三、v10 健壮性补强（钩子层）

### 3.1 WMS 锁内违规修复（`scheduleSyncScanner`）

`DisplayContentStubImpl.focusChangedLw` 与 `BaseMiuiPhoneWindowManager.onDefaultDisplayFocusChangedLw` 运行在 **WMS 全局锁内**，原实现直接调 `syncScanner()`——其内部含 Keyguard binder 查询（`isKeyguardLocked()`）、锁屏时 `QR_STOP` 广播、`XposedBridge.log`，违反 v9.3 死锁教训（AMS 锁 ↔ WMS 锁交叉）。

修复：两个 focus 钩子体内只做廉价字段捕获（`fgDisplayContent` / `fgWmsFromStub` / `fgWms`），末尾改调 `scheduleSyncScanner()`：

```
scannerSyncPending 合并标志 → 主 looper Handler 投递 → scanSyncRunner → syncScanner()
```

`syncScanner` 现仅在主线程执行（主 looper 三个来源：scanSyncRunner / 2s 轮询 / QR_SCAN 广播接收器）。

### 3.2 `binderDied` QR 镜像状态复位

App 进程死亡（keeper 触发点）时复位 `qrScanEnabled/tracking/qrMissCount/scanning`，与既有 `cachedState="OFF"`、`gestureCaptureEnabled=false` 对齐：

- 若不复位 `tracking`，App 重启后 `restoreQrScanState()` 重发 `QR_SCAN` 时 `want==scanning` 无变化，且 `tracking` 残留 true → 首帧发 `QR_FRAME` 而非 `QR_START` → **付款码镜像永不重新上屏**（与 v10.2 锁屏停扫不重置 tracking 同源）。
- `scanning=false` 停扫，避免对死亡进程持续捕获/广播；App 重启后由其 `restoreQrScanState()` 重新拉起。

### 3.3 扫描器运行时健康状态上报

| tag | 语义 | 上报时机 |
|---|---|---|
| `qr_capture` | 捕获基础设施（bounds/token/capture 链）健康 | 首次失败 `retry`；≥3 次连续失败 `err`；恢复 `ok`（仅状态翻转时上报） |
| `qr_detect` | 完整管线产出过 LOCK | 首次 `QR LOCK` 报 `ok` |

`HookStatus.report` 线程安全（synchronized + 300ms 合并 + 重试持久化），扫描线程可直接调用。设置页 HookStatus 卡可区分"扫描器损坏 / 空闲 / 正常"。

### 3.4 失败退避 + 日志收敛

- `scanFailStreak ≥ SCAN_FAIL_BACKOFF_STREAK(3)` → 扫描间隔退避到 `SCAN_FAIL_BACKOFF_MS(30s)`；恢复即归位（`onScanInfraOk`）。
- `captureInternal` 失败日志按 64 次限频；`onScanInfraFailure` 日志按 (streak & 0x3F)==1 或 streak≤4 限频。
- 移除 per-pass `[Scan] pass N` 日志（保留 enabled/disabled/QR LOCK/QR LOST 状态翻转日志，版本识别仍可用）。

---

## 四、P1 锁屏竞态修复（本任务）

### 4.1 根因

扫描线程在途 `scanOnce`（`SystemServiceHook.java`）开头只检查 `qrScanEnabled`，**不检查 `scanning` / 解锁状态**。用户锁屏瞬间，在途扫描帧仍是"灭屏前最后一帧"，命中 QR → `sendQrCrop(first=true)` 发 `QR_START`；而锁屏的 `QR_STOP`（主线程 `syncScanner`）与它先后投递，`QR_START` 可能后到。App 侧 `qrReceiver` 的 `QR_START` 分支仅门控 `qr_scan_enabled` 偏好，状态机 `BusinessStart` 亦无解锁门控 → `occupyPage` → `screenOn()` + 显示付款码（keep-awake 随态开启）。

**后果**：锁屏后背屏"复活"显示付款码，违背 v10.2 定案"辅助支付资格 = 主屏解锁 ∧ 主屏当前显示付款码"。

### 4.2 修复（App 侧事件源门控）

`SubScreenService.qrReceiver` 的 `QR_START` 分支，在既有偏好门控之上增加：

```java
if (keyguardManager != null && keyguardManager.isKeyguardLocked()) {
    return;   // 迟到的在途 QR_START 不得在锁屏后重新占用背屏
}
```

- 与状态机既有 `keyguardProvider`（`!isKeyguardLocked()` 现查）语义一致。
- 放在事件源（receiver），**不触碰定型状态机**（v10.2 §七 稳定性契约）。
- 自愈兜底：即便门控窗口内误占用（锁屏过渡瞬间 keyguard 尚未锁定），随后 keyguard 锁定 → `syncScanner` 停扫 → `QR_STOP` → `BusinessEnd` → 收起，~2s 内自愈。

---

## 五、广播协议（v10.3 变更部分）

| Action | 方向 | 载荷 | 说明 |
|---|---|---|---|
| `QR_SCAN` | App→Hook | `enable` | 总开关（不变） |
| `QR_START` | Hook→App | `jpeg`, **`modules`** | 会话开始；`modules` = 版本 module 数 N（新） |
| `QR_FRAME` | Hook→App | `jpeg`, **`modules`** | 跟踪刷新；`modules`（新） |
| `QR_STOP` | Hook→App | — | 会话结束（丢码/锁屏） |

兼容性：旧 hook 不带 `modules` → App `getIntExtra("modules", 0)` → `QRCodePage` 走 `fallbackBoxPx`（整图 FIT_CENTER），向后兼容降级。

---

## 六、已知遗留（本次未处理，记录备查）

| 编号 | 问题 | 影响 / 建议 |
|---|---|---|
| P2 | `qrMissCount` / `scanFailStreak` 非 volatile：主线程 `syncScanner`、binder 线程 `binderDied` 写，扫描线程读 | int 赋值原子、最坏丢一次计数，无崩溃；建议 volatile |
| P3 | `displayCode` 的 `N/(N+8)` 重裁依赖"裁剪 = 码区 + 4-module 静区"契约；`sendQrCrop` 边缘 clamp 破坏对称 | 码贴主屏边缘时重裁可能切码（支付码居中，罕见）；`QUIET_MODULES` 两端硬编码耦合，注释固化 |
| P4 | QR 亮度 `GET_BRIGHTNESS` 无 requestId，上一会话迟到回包可能覆盖捕获值 | 恢复精度偏差；可复用 ConfigScreen 的 `lastRequestId` 机制 |
| P5 | `qr_detect` HookStatus 只报 `ok`，解码持续失败（区别于"无码"）无状态 | 语义上可接受；状态卡显示 "installed" 略误导 |
| M4 | `RearGestureInjector.reset()` 在 gate 翻转时 post UP，可能与排队中的 DOWN/MOVE 乱序 | v9.3.2 遗留；reset 时应清注入队列或加序列号 |

---

## 七、验证

- `assembleDebug` BUILD SUCCESSFUL；`adb install -r` 至 ffe270c8 成功。
- 本次含 hook 变更（`detectQr` 格式、`modules` 广播、`scheduleSyncScanner`、`binderDied` 复位、退避/状态上报），**需完全重启手机**生效。
- 重启后观测：
  - `adb logcat -s SystemServiceHook | grep "QR LOCK"` → 应见 `rect=... n=NN`（N 为版本 module 数，与码版本一致）。
  - 背屏付款码：码恒 406px、白边恒 80px（ISO 静区达标）、无黄框、右偏 130px 避让摄像头；不同版本码视觉布局一致。
  - P1 验证：付款码在场时按电源键锁屏 → 背屏应随 `QR_STOP` 收起为 OFF，**不出现锁屏后再次亮起显示码**。

## 八、关键代码位置

| 环节 | 位置 |
|---|---|
| `detectQr` 仿射重建 / 输出 `QR:x,y,w,h,n` | `hook/SystemServiceHook.java` |
| `sendQrCrop` `modules` extra | `hook/SystemServiceHook.java` |
| `scheduleSyncScanner`（锁内投递） | `hook/SystemServiceHook.java` |
| `binderDied` QR 状态复位 | `hook/SystemServiceHook.java` |
| 退避 / `qr_capture`/`qr_detect` 上报 | `hook/SystemServiceHook.java` |
| P1 `QR_START` 解锁门控 | `SubScreenService.java` `qrReceiver` |
| 显示归一化 / 剥离静区 / 偏移 | `service/servicepage/QRCodePage.kt` |

---

*本文档由 v10.3 会话整理。核心产出：QR 镜像显示管线收尾（裁剪精确化 + 显示归一化 + 摄像头偏移）、v10 钩子健壮性补强、P1 锁屏竞态修复，以及 P2–P5 / M4 遗留记录。*
