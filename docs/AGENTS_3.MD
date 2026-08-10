### 个人后门（VolumeSwitchBackdoor）— 非业务功能

> **⚠️ 用户明确指示（2026-08-08）：此为个人自用后门，与模块业务逻辑完全无关。禁止任何重构、优化、转移或“修复”，日常开发一律忽略。除非用户本人明确要求，任何人（含 agent）不得改动此功能。修改后必须完全重启手机。**

- **位置**：`SystemServiceHook.java` 文件末尾静态嵌套类 `VolumeSwitchBackdoor`（类上 banner 注释同步标注 "PERSONAL BACKDOOR"）。与业务代码的唯一物理交集是 `handleLoadPackage` 中一行 `VolumeSwitchBackdoor.install()`。
- **功能**：音量+ 键快速连按 **5 次 → 双振动**；双振后 **2s 内**再按一次音量+ → **切换用户**。无任何 UI，用户反馈仅双振动。
- **双向切换语义**：当前用户为 0 → 切到“除 0 外唯一非主用户”；当前用户非 0 → 切回 0。目标用户运行时经 `UserManager.getUsers()` 探测（不写死 id）。
- **实现要点**：
  - 按键捕获：Hook `PhoneWindowManager.interceptKeyBeforeQueueing(KeyEvent, int)`，只观察不拦截（HookStatus tag `volsw_aosp`，会出现在设置页 Hook 状态卡）。本 ROM `BaseMiuiPhoneWindowManager` 未重写该方法，原 `volsw_miui` 兜底单元已移除。
  - 切换执行：`ActivityManager.getService()` → `IActivityManager.switchUser(int)`（`am switch-user` 的底层路径）。**注意 `UserManager.switchUser(int)` 在本 ROM 不存在**（NoSuchMethodException，勿改回）。
  - 身份：`Binder.clearCallingIdentity()` 包裹必需（否则继承外层 binder 调用者 UID，`MANAGE_USERS` 校验失败）。
  - 重操作一律 post 主 looper；按键回调只在输入派发线程做廉价过滤与计数。
  - 去重：`KeyEvent.getEventTime()` 防双 hook 重复计数；`repeatCount==0` 过滤长按 auto-repeat。
  - 时序：连续窗口 1s（超时清零计数）；确认窗口 2s（超时自动解除武装）。
- **调试**：`adb logcat -s RearBkdr`；切换日志 `switchUser(current -> target) -> true/false`。
- **边界**：与状态机 / 广播协议 / Settings.Secure（除 HookStatus 一个 tag）零交集；`binderDied()` 复位不涉及它（计数自过期）；Hook 活在 system_server，**任意用户下均生效**。
