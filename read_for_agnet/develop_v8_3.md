# SubDashboard v8.3 — Greeze 冻结修复（背屏双击失效 Bug）

## 症状

主屏锁屏息屏约 10 秒后，背屏双击完全失效：屏幕不亮（或闪亮后即黑），像素时钟不上屏。主屏点亮（解锁 / 插电 / 电源键）后双击恢复。官方应用运行与否现象一致；亮度轮询非病因。

## 根因（实机验证）

MIUI GreezeManager 在主屏熄灭约 10s 后将本模块进程（top.mlyr.subscreencenter, uid 10384）判为受限：

1. **广播缓存**：`BroadcastQueue` 打出 `Greezer Denial: ... need cached broadcast`，即使带 `FLAG_RECEIVER_FOREGROUND`、发送方为 system/shell 均被拒投 → `EVENT_USER_DOUBLE_CLICK` relay 永远到不了 App → 状态机不运转 → 时钟不上屏。
2. **输入挂起**：冻结进程不 ack 输入 → Presentation 窗口输入通道 ANR（WaitQueue 积压 DOWN/UP）。

硬件唤醒（KEY_WAKEUP → SurfaceFlinger On）、手势识别（`MiuiSubscreenDoubleTapGesture`）、Hook relay（`cachedState=="OFF"` 正确）全部正常，唯一断链在广播投递。

**触发条件（源码确认）**：`PolicyMaker.isAllowFreeze` 的 FGS 分支——模块有 FGS、非全球版（`isGlobal=false`）、主屏息屏 `mScreenOnOff=false` → `FREEZE_ABLE`。主屏点亮 → `GreezeManager: THAW ... reason: screen on` → 恢复。

## 修复（2 个 LSPosed Hook，system_server）

| Hook | 目标 | 行为 |
|---|---|---|
| 1 | `com.miui.server.greeze.power.PolicyMaker#isAllowFreeze(int)` | after → uid==10384 时 `setResult(0/CANNOT_FREEZE)`，永不进入冻结 |
| 2 | `com.miui.server.greeze.GreezeManagerService#isRestrictReceiver(Intent,int,String,int,String)` | after → calleeUid==10384 时 `setResult(false)`，广播不缓存 |

uid 运行时经 PackageManager 懒解析（防重装换 uid）；Hook 失败仅记日志，不影响 system_server。

## 验证

- `dumpsys greezer`：`SCREEN OFF` 后冻结列表为其他 uid，**10384 从未入列**，当前 pid 不在 `Frozen processes`。
- 屏幕 OFF 状态 `am broadcast EVENT_USER_DOUBLE_CLICK`：无 `Greezer Denial`，App 收到（`RDSM: event=UserDoubleClick from OFF`）→ `→SERVICE_ONLY` → 背屏唤醒。
- **物理双击**：息屏 10s+ 后连续双击，每次时钟都上屏并正常 OFF/SERVICE_ONLY 切换。

## 变更文件

- `LSPound Module/app/src/main/java/top/mlyr/subscreen/SubscreenHook.java`：新增 `greezeUid()`、`installGreezeExemptHooks()`，`handleLoadPackage` 中调用。
- 详细排查过程见 `read_for_agnet/greeze_freeze_rootcause_report.md`、`read_for_agnet/develop_v8_1.md`。

## 备注

双击后时钟约 3s 被状态机主动熄背屏（主屏仍灭 + 手势关 → `forceOff=true`），为既有逻辑非本 Bug。















###备注：v8.2为一次错误尝试（错误地认为主屏锁屏息屏导致背屏双击失效的问题出在binder无界轮询等问题），v8.2签出后合并回v8.1，v8.2的修改全量抛弃，故main分支由v8.1直接进入v8.3
