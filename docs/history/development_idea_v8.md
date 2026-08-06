# 背屏手势服务 — 设计构想 (v8 前瞻)

> 本文档为**构想与探索记录**，非已实现功能。记录了背屏常态化触摸检测 + 映射主屏滚动这一设想的灵感来源、可行性分析、技术路径与待验证问题。所有结论均为讨论产物，未经真机验证。

---

## 一、灵感来源

来自一台很老的魅族手机。该机型指纹传感器位于手机背面，因指纹传感器可识别上下滑动手势，魅族巧妙地将**食指在背侧传感器的上下滑动**映射到了屏幕上——平面中的上下文（列表、页面）可根据背侧传感器动作上下移动。单手握持时食指自然落在背侧，体验极佳，且**主屏完全无手指遮挡**。

本设想：Xiaomi 17 Pro 背屏显然也能识别上下滑动，机型足够小巧、单手握持食指即可在背屏上下滑动，可复刻这一体验。

### 核心价值

- **主屏无遮挡**：滚动时手指在背屏，主屏内容完全可见
- **直觉式操作**：背屏上下划 = 主屏内容上下移动，符合空间直觉
- **单手可用**：无需调整握持姿势

---

## 二、总体设想：背屏三大工作状态

| 状态 | 条件 | 行为 |
|---|---|---|
| **静默** | 背屏 OFF ∧ 主屏 OFF | 无触摸检测，零功耗，不干预 |
| **背屏使用** | 背屏有 ServicePage（屏幕 ON） | 提供 ServicePage 服务（当前 v7 架构，不新增行为） |
| **手势服务** | 主屏 ON ∧ 背屏无 ServicePage（OFF / OVERLAY_ONLY） | 背屏进入手势检测模式，触摸映射到主屏滚动 |

对应到现有状态机的语言：

```
状态一  OFF                                   （现状）
状态二  SERVICE_ONLY / OVERLAY_ON_SERVICE     （现状）
状态三  GestureMode（新状态，或 OVERLAY 变体）  （新增）
```

---

## 三、触摸数据源分析（已确认的客观事实）

### 3.1 屏幕 ON 时：MotionEvent 完整可用

`MiuiSubscreenDoubleTapGesture.onPointerEvent(MotionEvent)` 是背屏所有触控事件的统一入口。

- `MiuiGestureMonitor`（运行在 InputReader 管线）按 displayId=1 分发指针事件
- 每个 `MotionEvent` 都经过该类的手势状态机分析（距离阈值 100px、时间阈值 400ms）
- 不满足手势条件的事件（单 tap、长按、滑动）被静默丢弃——**原始数据被消费但未暴露**

**Hook 点已完全掌握**：`subscreen_touch_event.md` 已完整记录该类的类结构、常量、状态机、调用链，零逆向成本。

**事件包含的原始数据**（Android 标准 `MotionEvent`）：
- `getAction()` — ACTION_DOWN(0) / UP(1) / MOVE(2)
- `getX()` / `getY()` — 触摸坐标
- `getEventTime()` — 事件时间戳
- `getPointerCount()` / `getPointerId()` — 多点触控
- `getPressure()` — 压力
- `getDisplayId()` — 始终为 1（背屏）

### 3.2 屏幕 OFF 时：只有 KeyEvent，没有 MotionEvent

从 `subscreen_touch_event.md` 确认，WAKE 与 SLEEP 是两条完全独立的输入管线：

| 维度 | WAKE（OFF→ON） | SLEEP（ON→OFF） |
|---|---|---|
| 输入类型 | `KeyEvent` | `MotionEvent` |
| 入口类 | `PhoneWindowManagerStubImpl` | `MiuiSubscreenDoubleTapGesture` |
| 触发条件 | `event.isWakeKey() && displayId==1` | 双点手势识别 |

**屏幕 OFF 时，内核/固件只向框架发出 `KEYCODE_WAKEUP`，不输出连续轨迹 MotionEvent。** 触控 IC 在 OFF 模式下大概率处于低功耗"唤醒扫描"状态，不提供连续坐标追踪。

**结论**：无法在屏幕真正 OFF 的状态下获得连续触摸轨迹。这是硬件层面的事实，非 Android 框架可绕过。

---

## 四、关键设计决策：视觉 OFF 但技术 ON

### 4.1 问题

手势服务要求背屏持续输出 MotionEvent，但屏幕 OFF 时触控 IC 不追踪连续轨迹。

### 4.2 解决方案

**让背屏显示状态为 ON，但渲染纯黑（OLED 黑像素不发光）**：

- 显示控制器激活 → 触控 IC 全模追踪
- OLED 纯黑 → 面板无像素发光，功耗接近零
- 用户视觉上"熄灭"，digitizer 技术上"激活"

### 4.3 功耗代价（需实测）

| 组件 | 状态 | 功耗影响 |
|---|---|---|
| OLED 面板 | 纯黑不发光 | ≈ 零 |
| 显示控制器 | 激活 | 小幅增加 |
| 触控 IC | 全模追踪 | **未知，需实测** |

如果触控 IC 全模追踪明显耗电（半小时 5-8%），功能需标记为可选开关。这是**最大的不确定性**。

---

## 五、技术路径一：Hook `onPointerEvent` + 广播 relay（保守方案）

```
主屏唤醒（DisplayListener#0）
  → RearDisplayStateMachine: OFF → GestureMode
    → screenOn() → 背屏亮起（黑底 OLED）
    → showOverlay(GestureDetectionOverlay)
      → 全屏透明 View，监听 MotionEvent
      → 识别上下滑动：DOWN 记起点，MOVE 算 delta，UP 释放
      → delta 广播到 system_server
        → InputManager.injectInputEvent(ACTION_SCROLL)
          → 主屏上下滚动
主屏熄屏
  → GestureMode → OFF (screenOff + dismiss)
```

### 延迟分析

广播路径已优化至 ~5ms（`FLAG_RECEIVER_FOREGROUND`）。总链路：触控 → system_server → 广播 → App → 广播回 system_server → 注入。约 10ms 内，低于触控感知阈值（50ms）。

### 局限

两跳 Binder + 广播，虽可用但非最优。且 App 进程在触控高频下需持续存活。

---

## 六、技术路径二：system_server 内直接注入（零延迟方案）

### 6.1 设想

Hook 代码运行在 system_server 进程内（UID 1000，root/system 权限），能否直接调用 `InputManager.getInstance().injectInputEvent()`，构造真正的 MotionEvent 并指定目标 Display = 主屏（Display 0）？

相当于**在系统底层直接把背屏触摸坐标"平移"并伪造到主屏**。响应速度理论上零延迟，且不受 APK 层或广播管线影响。

### 6.2 核心障碍：AOSP 自注入保护

```java
// InputManagerService.java (AOSP)
private boolean injectInputEventInternal(InputEvent event, int pid, int uid, int mode) {
    if (pid == Process.myPid()) {
        Log.w(TAG, "Ignoring injectInputEvent() from pid=" + pid + ".");
        return false;  // ← 拒绝 system_server 自己的注入
    }
    // ...
}
```

设计意图：防止 system_server 内部代码意外向自身注入。Hook 代码跑在 system_server pid 下，直接调用会被此检查挡掉。

### 6.3 绕过方案：再多一层 Hook

在现有 Hook 基础设施内对 PID 检查做 patch：

```
MiuiSubscreenDoubleTapGesture.onPointerEvent(MotionEvent)
  └─ [afterHookedMethod]
       ├─ 读背屏事件的 delta (action / x / y / time)
       ├─ 构造新 MotionEvent → setDisplayId(0) → 坐标映射到主屏
       └─ IMS.injectInputEvent()  ← 调用前 hook 掉 pid 检查
            └─ [HOOK] pid 改为非 self pid → nativeInjectInputEvent 放行
```

Hook 代码运行在 system_server ClassLoader 下，可直接反射访问 `InputManagerService` 私有方法（包括 `nativeInjectInputEvent`），跳过 Java 层 PID 检查。

### 6.4 速度对比

| 方案 | 链路 | 延迟 |
|---|---|---|
| 广播 relay | system_server → AMS → App → IMS → 注入（2 次 Binder 往返） | ~5-10ms |
| system_server 直接注入 | InputReader → Hook → JNI → InputDispatcher（0 次 Binder 往返） | 微秒级 |

### 6.5 事件构造选择

两条路：

**路 A：伪造 touch（不推荐）**
`ACTION_MOVE` 注入要求先有 `ACTION_DOWN` 配对。主屏上凭空出现的 DOWN 可能被前台应用解释为意外 tap，与当前触控状态冲突。

**路 B：AXIS_VSCROLL 滚轮事件（推荐）**
```java
MotionEvent event = MotionEvent.obtain(...);
event.setAction(MotionEvent.ACTION_SCROLL);
event.setSource(InputDevice.SOURCE_CLASS_POINTER);
coords.setAxisValue(MotionEvent.AXIS_VSCROLL, deltaY);
```

Android 内建的非触摸滚动事件，原生被 `ScrollView` / `RecyclerView` / `LazyColumn` 消费。**不需要 ACTION_DOWN 配对，不干扰主屏当前触控状态**——滚动就是滚动，无论主屏有没有手指。

---

## 七、坐标映射

`MotionEvent` 的 displayId 字段决定 InputDispatcher 路由到哪块屏。将背屏（Display 1, 904×572）的相对坐标平移映射到主屏（Display 0, 1220×2656）空间即可。

对滚动场景，推荐**相对位移语义**而非绝对坐标：
- DOWN 记录起点 → 之后每次 MOVE 计算 delta
- 只注入相对 delta，映射为 AXIS_VSCROLL 值
- 不需要精确的绝对坐标映射，避免比例失真

---

## 八、状态机集成

### 8.1 新状态 GestureMode

```
OFF ──主屏ON──→ GestureMode     (screenOn + showGestureOverlay)
GestureMode ──主屏OFF──→ OFF     (dismiss + screenOff)
GestureMode ──用户双击──→ SERVICE_ONLY (screenOn + showService)
SERVICE_ONLY ──主屏ON∧背屏无Service──→ GestureMode
```

### 8.2 关键监测点

主屏 ON/OFF 检测：`DisplayManager.DisplayListener` 监听 Display #0（主屏）。现有 `HostPresentation` 已有 displayListener 基础设施，扩展即可。

### 8.3 与现有状态的兼容

- GestureMode 与 OVERLAY_ONLY 的区别：GestureMode 的手势 overlay 不显示内容（纯黑），且持续存在（非短暂通知）
- 充电等 OverlayRequest 到达时：GestureMode 应叠加 Charging overlay 或短暂退出
- 用户双击背屏：应退出 GestureMode 进入 SERVICE_ONLY（保留现有双击唤醒逻辑）

---

## 九、可行性结论

### 已确认可行（有明确技术路径）

| 项 | 状态 |
|---|---|
| 屏幕 ON 时获得原始 MotionEvent | ✓ Hook `MiuiSubscreenDoubleTapGesture.onPointerEvent` |
| 视觉 OFF 技术 ON（纯黑 OLED + digitizer 激活） | ✓ 方案明确 |
| system_server 内直接注入（绕 PID 检查） | ✓ 多一层 Hook 即可 |
| AXIS_VSCROLL 非触摸滚动事件 | ✓ Android 原生机制 |
| 状态机三态集成 | ✓ 与现有架构兼容 |

### 未知 / 待验证

| 项 | 风险 | 验证方式 |
|---|---|---|
| 触控 IC 全模追踪功耗 | **高**（可能影响续航） | 真机长时间实测 |
| `InputManagerService` PID 检查在 Xiaomi fork 中的实现 | 低（AOSP 标准） | 反编译 services.jar 确认 |
| 背屏纯黑 + digitizer 激活时系统是否干预（如自动休眠） | 中 | 真机观察 |
| AXIS_VSCROLL 在目标应用中的消费率 | 中 | 多应用测试 |
| 主屏当前焦点窗口的滚动响应 | 低 | 验证即可 |

---

## 十、待办 / 后续步骤

1. [ ] 反编译确认 Xiaomi `InputManagerService.injectInputEvent` 的 PID 检查实现
2. [ ] 真机验证"纯黑 + digitizer 激活"的功耗
3. [ ] 验证背屏纯黑状态能否长期保持（系统是否干预）
4. [ ] 实现 `onPointerEvent` Hook + MotionEvent 数据提取
5. [ ] 实现 system_server 内注入（PID 检查 patch）
6. [ ] 状态机新增 GestureMode 状态
7. [ ] 主屏 DisplayListener 集成
8. [ ] 多应用滚动消费率测试

---

*本文档基于 `subscreen_touch_event.md`、`develop_v7.md`、REAREye 源码分析的已有客观事实与讨论推演，标注"待验证"的项目未经真机测试，不作为定论。*
