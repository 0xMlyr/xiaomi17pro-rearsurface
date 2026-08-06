# MRSS 背屏充电动画分析报告

## 项目背景

**MiRearScreenSwitcher (MRSS) v3.2.0** — Xiaomi 17 Pro 双屏管理工具，基于 Flutter + Shizuku（免 Root），作者 AntiOblivionis。

---

## 架构总览

```
用户插电
  │
  ▼
ChargingService.java          ← 前台 Service，监听 ACTION_POWER_CONNECTED
  │
  ├─ 获取 PARTIAL_WAKE_LOCK (8s)
  ├─ RearAnimationManager.startAnimation(CHARGING)
  ├─ 启动 RearScreenChargingActivity（主屏→移至 Display #1）
  └─ 如启用 AlwaysOn: 启动 100ms KEYCODE_WAKEUP 循环
  │
  ▼
RearScreenChargingActivity.java   ← Activity on Display #1
  │
  ├─ 强制设置背屏 DPI
  ├─ setContentView(activity_rear_screen_charging.xml)
  ├─ ValueAnimator: fillLevel 0→目标 (2000ms, DecelerateInterpolator)
  ├─ TextView 淡入动画 (800ms, 延迟 600ms)
  └─ 8s 后自动 finish()
  │
  ▼
LightningShapeView.java       ← 核心渲染器 (extends View)
  │
  ├─ 每帧 Choreographer.FrameCallback 驱动
  ├─ 加速度计驱动重力倾斜
  ├─ Canvas 2D 绘制: 液体 + 波浪 + 气泡 + 光影
  └─ FPS 性能监控
```

### 动画中断协调

```
RearAnimationManager (线程安全状态机)
  ├─ AnimationType: NONE / CHARGING / NOTIFICATION
  ├─ startAnimation(type) → 返回旧动画类型
  ├─ endAnimation(type) → 返回是否应恢复启动器
  └─ sendInterruptBroadcast() → 包内广播强制结束旧动画
```

---

## 技术栈

| 层级 | 技术 | 说明 |
|---|---|---|
| **渲染** | Android Canvas (`View.onDraw()`) | 纯 2D 绘制，无 OpenGL/Vulkan |
| **硬件加速** | `LAYER_TYPE_HARDWARE` + Manifest `hardwareAccelerated=true` | Canvas 经 GPU 合成 |
| **动画驱动** | `Choreographer.FrameCallback` | VSync 同步，60fps |
| **缓动动画** | `ValueAnimator` (DecelerateInterpolator 2.5f) | 液体填充上升 |
| **进入动画** | `ViewPropertyAnimator` (alpha + scale) | 数字淡入 |
| **传感器** | `Sensor.TYPE_ACCELEROMETER` (UI 延迟) | 重力倾斜液体 |
| **图形解析** | `androidx.core.graphics.PathParser` | 解析内嵌 SVG path |
| **IPC** | Shizuku UserService (AIDL) | Shell 命令执行 |
| **保活** | `ForegroundService` + `START_STICKY` | 服务不杀 |
| **跨屏** | `service call activity_task 50` (Shizuku Shell) | 移动 Task 到 Display #1 |

---

## 渲染管线详解

### LightningShapeView — 两种模式

**模式 1: 闪电容器模式（已弃用）**
- 用 `PathParser.createPathFromPathData()` 解析硬编码 SVG 路径（1024×1024 viewBox 的闪电形状）
- 6 层级联绘制：玻璃阴影 → 反射光 → 液体填充（被路径裁剪）→ 边框 → 高光 → 内部辉光

**模式 2: 全屏液体模式（当前默认）** ← `setFullScreenMode(true)`
- 跳过闪电形状裁剪，液体从底部填满全屏
- 每帧调用 `drawFullScreenLiquid()`:
  ```
  1. 构建波浪路径 (重力倾斜 + Math.sin 波形)
  2. 绘制纯色液体 #34C759 (iOS 电池绿)
  3. 绘制底部阴影渐变 (深黑色→透明)
  4. 绘制 6 个气泡 (上升 + 重力漂移)
  5. 绘制左边缘光泽
  ```

### 波浪算法

```java
// 4 个完整正弦波，振幅 8px，经 Choreographer 时间驱动
Math.sin((x / width * 4 * Math.PI) + waveOffset) * 8f

// waveOffset 周期约 0.67 秒
(elapsedNanos / 1_000_000_000.0) * Math.PI * 1.5
```

### 重力倾斜效果

```java
// 加速度计平滑 (指数移动平均)
tiltX = tiltX * 0.95 + x * 0.05;   // 左右倾斜影响波浪斜度
tiltY = tiltY * 0.95 + y * 0.05;   // 上下倾斜影响气泡漂移

// 气泡位置偏移
gravityOffsetX = -tiltX * 5;
gravityOffsetY = tiltY * 2;
```

### 气泡系统

| 参数 | 值 |
|---|---|
| 数量 | 6 个 |
| 半径 | 2.5 ~ 6.0 px |
| 颜色 | `0x80FFFFFF` (50% 透明白) + `BlurMaskFilter(2px)` |
| 高光 | `0xB0FFFFFF` (69% 白) |
| 初始位置 | 宽度分数 {0.2, 0.4, 0.6, 0.8, 0.3, 0.7} |
| 上升速度 | 0.002 /帧（约 8.3 秒从底到顶） |
| 水平漂移 | 跟随 `tiltX`、`tiltY` |

---

## 色彩方案

| 元素 | 颜色 | 说明 |
|---|---|---|
| 液体填充 | `#34C759` | iOS 标准电池绿 |
| 背景 | `#000000` | OLED 纯黑 |
| 电量数字 | `#FFFFFF`, 60sp bold | 白色 |
| 数字阴影 | `#80000000`, 6px 偏移, 12px 模糊 | 增强可读性 |
| 气泡 | `0x80FFFFFF` + BlurMaskFilter(2px) | 半透明白 |
| 气泡高光 | `0xB0FFFFFF` | |
| 底部暗影 | `0x00 → 0x20000000 → 0x40000000` 渐变 | 液体底部压暗 |
| 左边缘光泽 | `0x00 → 0x30FFFFFF → 0x20FFFFFF → 0x00` 渐变 | 玻璃质感 |

---

## 性能优化（v3.5–v3.17 迭代）

| 优化策略 | 实现 |
|---|---|
| **对象复用** | 所有 Path/Paint 在 `init()` 一次分配，`reset()` 复用 |
| **Shader 缓存** | `LinearGradient` 仅在 view 尺寸变化时重建 |
| **波浪预计算** | 200 点数组，仅 `offset > 0.01f` 或宽度变化时重算 |
| **零 GC 绘制** | `onDraw()` 内不 new 任何对象 |
| **FPS 诊断** | 每 60 帧输出 `LightningPerf` 日志 |

---

## 资源文件清单

### 核心文件

| 文件 | 类型 | 作用 |
|---|---|---|
| `LightningShapeView.java` | Custom View | 全部视觉渲染（Canvas: 液体、波浪、气泡、重力） |
| `RearScreenChargingActivity.java` | Activity | 生命周期、DPI 强制、自动关闭 |
| `ChargingService.java` | Service | 电源事件监听、动画启动、100ms 唤醒循环 |
| `RearAnimationManager.java` | 状态机 | 充电动画/通知动画的冲突协调 |
| `activity_rear_screen_charging.xml` | Layout | FrameLayout 内嵌 LightningShapeView + 电量 TextView |

### 辅助文件

| 文件 | 作用 |
|---|---|
| `DisplayInfoCache.java` | 缓存背屏宽高/DPI/Cutout |
| `RearDisplayHelper.java` | 解析 `dumpsys display` |
| `ITaskService.aidl` | Shizuku AIDL 接口 |
| `AndroidManifest.xml` | `miui.rear.policy="miui"` 是关键 meta-data |

### 不存在的内容

- **无** PNG/WebP 充电动画图片资源
- **无** SVG 文件（闪电路径是 Java 硬编码字符串）
- **无** GLSL/Vulkan Shader（`activity_vulkan_charging.xml` 引用了一个不存在的 `VulkanSurfaceView` 类）
- **无** Lottie/PAG 动画文件
- **无** `raw/` 目录

---

## 与 SubDashboard 的可复用性评估

| 组件 | 可复用性 | 说明 |
|---|---|---|
| `LightningShapeView` | **高** | 纯 Canvas 绘制，零外部依赖，可直接移植 |
| 波浪+气泡算法 | **高** | 可独立抽取为通用 UI 组件 |
| `Choreographer.FrameCallback` 驱动 | **已兼容** | 我们的 Dashboard 已用 HandlerThread + postDelayed，升级为 Choreographer 会更流畅 |
| 加速度计重力倾斜 | **可选** | 需 `SENSOR_SERVICE`，寄生在 `com.miui.home` 里也安全 |
| `ChargingService` + Shell 唤醒 | **不推荐** | 需 Shizuku + ForegroundService，与我们的 LSPosed 体系冲突 |
| 电量广播监听 | **可选** | 在 Dashboard 里加个 BroadcastReceiver 即可 |

### 移植建议

在 `DashboardPresentation` 或新增 `ChargingOverlay` 中：
1. 复制 `LightningShapeView` 的 `drawFullScreenLiquid()` 方法体
2. 用 `Choreographer.FrameCallback` 替代当前的 `Handler.postDelayed` 刷新
3. 注册 `Intent.ACTION_BATTERY_CHANGED` 获取电量百分比
4. Wave/bubble 的对象全部预分配复用（避免在 `miui.home` 进程内产生 GC 压力）
