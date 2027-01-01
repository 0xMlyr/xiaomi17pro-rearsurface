# Develop Log — 2027-01-01

## 1. 构建环境修复：Configuration Cache 兼容

- 现象：`gradle.properties` 启用 `org.gradle.configuration-cache=true` 后，默认构建在最后写配置缓存阶段失败（4 条 external process 问题）。
- 根因：`app/build.gradle.kts` 的 `runGitCommand()` 用 `ProcessBuilder` 在配置期启动 `git`，与 Gradle 9.5 配置缓存不兼容。
- 修复：改为 `providers.exec { commandLine("git", *args) }.standardOutput.asText.get()`。
- 结果：默认构建 `BUILD SUCCESSFUL`，配置缓存正常 `stored`/`reused`。

## 2. 移除自用后门功能

- 删除 `SystemServiceHook.java` 中的 `VolumeSwitchBackdoor` 内嵌类及 `install()` 调用、相关注释。
- 删除文档 `docs/AGENTS_3.MD`（该后门说明）。
- 后门原行为：音量上键 5 连击 + 2s 内确认 → 切换主用户 / 非主用户（`IActivityManager.switchUser`）。

## 3. 开机首次自启（boot pull-up）

- 背景：开机后用户需手动点一次图标才能启动 `SubScreenService` 并完成 Binder 保活。历史上：
  - 应用层 `BootReceiver`（v5 移除）受 stopped state 与 MIUI `checkApplicationAutoStart()` 限制；
  - Hook 侧 `handleLoadPackage + 5s` 拉起（v6）因崩溃循环风险在 v9.4 起被注释禁用。
- 实现（`SystemServiceHook.java`）：
  - system_server 命令接收器新增监听 `ACTION_BOOT_COMPLETED` 与 `ACTION_USER_UNLOCKED`。
  - 收到后 `scheduleBootPullUp()`：等待用户已解锁（`UserManager.isUserUnlocked()`），再延迟 1s（`BOOT_PULL_UP_DELAY_MS = 1000L`）调用 `startApk()`。
  - `startApk()` 改为返回 `boolean`；失败做有限重试（5s / 15s），成功则置 `bootPullUpDone`，避免崩溃循环。
- 验证：设备 `ffe270c8` 重启解锁后自动拉起成功，无需手动点击图标。

## 备注

- `SystemServiceHook.java` 中另有一处**历史遗留未提交**改动（QR 首次发现时解码验证：`detectCode/detectQr` 增加 `verify` 参数、`verifyRejectCount` 计数），与本次工作无关，仍保留在工作区。


## 关键逆向发现

- Xiaomi 17 Pro 背屏 Display #1 的 flags 值 0x418B：PRESENTATION(8) + TRUSTED(128) + OWN_DISPLAY_GROUP(256) + ROTATES_WITH_CONTENT(16384)。未使用 Android 16 原生定义的 FLAG_REAR (0x2000)
- 背屏拥有独立 PowerGroup (groupId=1)，与主屏 (groupId=0) 在 PMS 层完全隔离
- 双击 WAKE 与双击 SLEEP 走两条不同输入管线：WAKE 为 KeyEvent 经 PhoneWindowManagerStubImpl → DTM，SLEEP 为 MotionEvent 经 MiuiSubscreenDoubleTapGesture → PMS
- 系统超时、电源键、双击三种熄屏路径互不重叠，仅在 Handler Sandman 收束到 sleepPowerGroupLocked
- WindowManagerServiceStub 为实现 `@MiuiStubHead` 的 vendor 扩展，实现类在运行时从外部 jar 动态加载

---

## 已知局限

| 局限 | 原因 |
|---|---|
| 电源键强制息屏无法阻止 | 需 SleepToken + DreamService + platform 签名 |
| AOD 真息屏显示不可行 | 已探索 6 条路径，均触达权限/框架壁垒 |
| 应用安装后首次需手动打开 | Android stopped state 机制 |
| PMS 实例捕获依赖首次背屏事件 | handleDualScreenCoverEvent 触发前 power 控制失效（窗口极短） |

---