Rear Display Framework - Display State Specification
1. Design Goal

背屏系统采用**事件驱动（Event-Driven）**架构。

整个系统中不存在任何页面之间的直接控制关系。

所有页面均通过 RearDisplayStateMachine（状态机）统一管理。

页面仅负责业务逻辑，不负责显示电源管理。

2. Terminology
ServicePage

ServicePage 是背屏主要业务页面。

特点：

全屏显示
主要交互
生命周期较长
由用户主动唤醒

创建条件：

用户双击背屏。

销毁条件：

用户主动关闭或超时。

ServicePage 不负责控制 OverlayPage。

OverlayPage

OverlayPage 是通知页面。

特点：

任意尺寸
任意位置
生命周期较短
不承担业务逻辑
可交互，但不得影响ServicePage交互
不影响 ServicePage

创建条件：

外界状态变化。

例如：

Notification
Charging
Battery Low
Alarm
...

OverlayPage 不负责息屏。

OverlayPage 不负责 ServicePage。

3. Display State

整个系统仅存在四种逻辑状态。

OFF
Display = OFF

Service = null

Overlay = null

背屏完全关闭。

OVERLAY_ONLY
Display = ON

Service = null

Overlay > 0

仅显示通知。

通知结束后返回 OFF。

SERVICE_ONLY
Display = ON

Service != null

Overlay = 0

用户正在使用背屏。

OVERLAY_ON_SERVICE
Display = ON

Service != null

Overlay > 0

通知覆盖在 ServicePage 上方。

通知结束后恢复 Service。

4. Events

整个系统仅响应以下事件。

UserDoubleClick

用户双击背屏。

OverlayRequest

请求创建通知。

来源：

Notification
Charging
BatteryLow
...
OverlayFinished

通知动画结束。

ServiceTimeout

Service 超时。

ServiceExit

用户主动关闭。

5. State Transition
OFF
Event	Next State	Action
UserDoubleClick	SERVICE_ONLY	ScreenOn → CreateService
OverlayRequest	OVERLAY_ONLY	ScreenOn → CreateOverlay
OVERLAY_ONLY
Event	Next State	Action
OverlayFinished	OFF	DestroyOverlay → ScreenOff
UserDoubleClick	OVERLAY_ON_SERVICE	CreateService

说明：

此时 Overlay 继续播放。

Service 在后台创建。

Overlay 结束后恢复 Service。

SERVICE
Event	Next State	Action
OverlayRequest	OVERLAY_ON_SERVICE	CreateOverlay
UserDoubleClick	OFF	DestroyService → ScreenOff
ServiceTimeout	OFF	DestroyService → ScreenOff
SERVICE_OVERLAY
Event	Next State	Action
OverlayFinished	SERVICE_ONLY	DestroyOverlay
UserDoubleClick	OFF	DestroyOverlay → DestroyService → ScreenOff
ServiceTimeout	OFF	DestroyOverlay → DestroyService → ScreenOff
6. Lifecycle
Overlay
Create

↓

Register Sensors

↓

Load Animation

↓

Show

↓

Animation Finished

↓

Destroy

↓

Release Sensors
Service
Create

↓

Register Sensors

↓

Load Renderer

↓

Interactive

↓

Destroy

↓

Release Sensors
7. Design Rules

Rule 1

ServicePage 永远不知道 Overlay 是否存在。

Rule 2

OverlayPage 永远不知道 Service 是否存在。

Rule 3

页面不得直接调用：

screenOn()

screenOff()

只能请求状态机。

Rule 4

页面不得直接创建其他页面。

例如：

Overlay createService()

禁止。

Rule 5

所有 IPC 最终统一转换为 Event。

例如：

Notification

↓

OverlayRequest

Charging

↓

OverlayRequest

DoubleClick

↓

UserDoubleClick

8. Controller Responsibility

整个系统唯一允许修改状态的对象：

RearDisplayStateMachine

负责：

当前状态
状态切换
页面创建
页面销毁
Display 电源
Timeout
Overlay 栈管理

除此之外，任何对象均不得修改 Display 状态。