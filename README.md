# RearSurface
Xiaomi 17 Pro 背屏控制模块。

这是一个 LSPosed 模块，将 Xiaomi 17 Pro 的背屏从官方生态中解放出来，进而通过二次开发实现自定义功能。

本模块全部代码由 AI （deepseek-v4-pro）完成，AI 还撰写了大量开发日志（位于 `docs` 文件夹内，对人类可读性较低），喂给 AI 将有助于二次开发。

安装与更新见 [Releases](https://github.com/0xMlyr/xiaomi17pro-rearsurface/releases)。

---

## 设备与环境

| 项目 | 值 |
|---|---|
| 设备 | 25098PN5AC (Xiaomi 17 Pro) |
| 系统 | Android 16 (SDK 36) / HyperOS 3.0.315.0 |
| Root | KernelSU / LSPosed (minVersion 93) |
| 背屏 | 904 × 572, 450 dpi, Display #1 |
| 构建 | AGP 9.3.1, Gradle 9.5.0, JDK 21 |

---

## 功能

### 当前能力（示例功能）

- QR Mirror：捕获主屏付款码镜像到背屏
- 背屏手势：将背屏映射为主屏触控板
- 壁纸：Canvans 绘制或导入媒体资源

### 背屏基础控制


- 唤醒 / 息屏
> Hook PMS BinderService，独立控制背屏 PowerGroup
- 亮度调节
> DisplayManager Binder（transact 16777200）
- 亮度查询
> Binder（transact 16777202），实时回读
- 自动亮度
> Settings.Secure + Binder（transact 16777214）
- 防超时息屏
> FLAG_KEEP_SCREEN_ON（Window 层）
- 双击拦截
> Hook `goTo / wakeUpWithDisplayId` (reason=6) 
- 禁用背屏保护
> Hook `DualScreenCoverManager.showCoverView`

---

## 状态机

背屏内容由单一状态机驱动，共 **7 个状态**：

| 状态 | 含义 |
|---|---|
| `OFF` | 黑屏 |
| `SERVICE_ONLY` | 仅服务页（如桌面） |
| `OVERLAY_ONLY` | 仅叠加页（如充电动画） |
| `OVERLAY_ON_SERVICE` | 服务页 + 叠加页 |
| `GESTURE_MODE` | 手势触控板 |
| `OVERLAY_ON_GESTURE` | 手势 + 叠加页 |
| `BUSINESS_SERVICE` | 模态业务占用（如二维码镜像） |

状态切换由事件驱动：

| 事件 | 含义 |
|---|---|
| `UserDoubleClick` | 双击背屏 |
| `ServiceRequest` / `ServiceOff` | 打开 / 关闭服务页 |
| `OverlayRequest` / `OverlayFinished` | 叠加页出现 / 超时结束 |
| `UserPresent` / `UserAway` | 解锁 / 锁屏 |
| `BusinessStart` / `BusinessEnd` | 业务占用开始 / 结束 |
| `ServiceTimeout` | 服务页超时（保留语义，不触发） |

说明：

- 叠加页多为短时通知（如充电动画），超时后自动移除。
- `BUSINESS_SERVICE` 是模态占用，任意状态下都可进入；正常退出时恢复到占用前的状态/页面，双击或息屏等关闭意图则丢弃栈回到黑屏。
- 手势层仅在「手势服务开启且用户在场」时显示（`GESTURE_MODE` / `OVERLAY_ON_GESTURE`）。

---

## 二次开发

新增功能时，建议**不要直接操作 Presentation 窗口或 View**——背屏显示由状态机统一调度（single authority），所有内容进出都必须以「事件」驱动。可以把其他自定义功能包装成「服务页」或「叠加页」这两类页面，再向状态机发出对应事件。

### 服务页（全屏应用页）

适合占据整个背屏的功能（桌面、仪表盘、启动页等）。继承 `ServicePage`：

```kotlin
class MyPage : ServicePage("my_page") {
    override fun createView(context: Context, display: Display): View = /* 你的 View */
    override fun onAttach(context: Context, display: Display, initialScreenOn: Boolean) {}  // 可选
    override fun onDetach() {}                                                            // 可选
    override fun onDisplayStateChanged(on: Boolean) {}                                    // 可选
}
```

触发方式（进入状态机的 `SERVICE_ONLY` / 相应状态）：

```kotlin
stateMachine.requestServiceOn(MyPage())            // 或
stateMachine.transition(Event.ServiceRequest(MyPage()))
```

### 叠加页（短时通知，0..N 共存）

适合盖在服务页之上的临时内容（充电动画、通知卡片等）。继承 `OverlayPage`：

```kotlin
class MyOverlay : OverlayPage("my_overlay") {
    override fun createView(context: Context, display: Display): View = /* 你的 View */
    override fun onShow(view: View) {}     // 可选
    override fun onDismiss(view: View) {}  // 可选
}
```

触发方式（叠加后按 `durationMs` 自动结束，发出 `OverlayFinished`）：

```kotlin
stateMachine.transition(Event.OverlayRequest(MyOverlay(), durationMs = 4000L))
```

### 模态占用

需要临时「独占」背屏时（如二维码镜像），用 `BusinessStart` 进入 `BUSINESS_SERVICE`；退出时状态机恢复占用前的状态/页面：

```kotlin
stateMachine.requestServiceOccupy(page)   // 进入
stateMachine.requestServiceOff()          // 退出并恢复
```

---

## 附项目结构

```
RearSurface/app/src/main/java/top/mlyr/rearsurface/
├── hook/
│   ├── SettingsHook.java           ← 注入 com.android.settings（入口改名/重定向）
│   ├── SystemServiceHook.java      ← 注入 system_server（权限/电源/保活/手势）
│   ├── HookUtil.java               ← 统一 retry + 反射工具
│   └── HookStatus.java             ← Settings.Secure 状态上报
├── SubScreenService.java           ← 前台 Service（生命周期/事件源）
├── MainActivity.kt                 ← Compose 控制面板
├── presentation/
│   ├── RearDisplayStateMachine.kt  ← 状态机核心
│   ├── HostPresentation.kt         ← Presentation 窗口 + 页面生命周期
│   ├── ServicePage.kt / ServicePageManager.kt
│   ├── OverlayPage.kt / OverlayPageManager.kt
│   └── BackgroundLayer.kt          ← 永久黑底
└── service/
    ├── servicepage/
    │   ├── DesktopPage.kt          ← 点阵时钟 (Compose Canvas)
    │   ├── DashboardPage.kt        ← 系统监控仪表盘
    │   └── ScreenViewDebug.java    ← cutout/圆角标定
    └── overlaypage/
        └── Charging.kt             ← Rive 充电动画
```

👾
